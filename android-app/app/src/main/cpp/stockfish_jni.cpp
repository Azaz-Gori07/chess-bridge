#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <iostream>
#include <memory>
#include <mutex>
#include <streambuf>
#include <string>
#include <thread>
#include <vector>

#include "attacks.h"
#include "misc.h"
#include "position.h"
#include "tune.h"
#include "uci.h"

#define LOG_TAG "StockfishJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

class QueueInStreamBuf : public std::streambuf {
public:
    void pushLine(const std::string& line) {
        {
            std::lock_guard<std::mutex> lock(mu_);
            if (closed_) return;
            queue_.push_back(line + "\n");
        }
        cv_.notify_one();
    }

    void close() {
        {
            std::lock_guard<std::mutex> lock(mu_);
            closed_ = true;
        }
        cv_.notify_all();
    }

    void reset() {
        std::lock_guard<std::mutex> lock(mu_);
        queue_.clear();
        current_.clear();
        closed_ = false;
        setg(nullptr, nullptr, nullptr);
    }

protected:
    int_type underflow() override {
        if (gptr() < egptr()) {
            return traits_type::to_int_type(*gptr());
        }
        std::unique_lock<std::mutex> lock(mu_);
        cv_.wait(lock, [this] { return !queue_.empty() || closed_; });
        if (queue_.empty()) {
            return traits_type::eof();
        }
        current_ = std::move(queue_.front());
        queue_.pop_front();
        setg(current_.data(), current_.data(), current_.data() + current_.size());
        return traits_type::to_int_type(*gptr());
    }

private:
    std::mutex mu_;
    std::condition_variable cv_;
    std::deque<std::string> queue_;
    std::string current_;
    bool closed_ = false;
};

class QueueOutStreamBuf : public std::streambuf {
public:
    void close() {
        {
            std::lock_guard<std::mutex> lock(mu_);
            if (!partial_.empty()) {
                lines_.push_back(std::move(partial_));
                partial_.clear();
            }
            closed_ = true;
        }
        cv_.notify_all();
    }

    void reset() {
        std::lock_guard<std::mutex> lock(mu_);
        lines_.clear();
        partial_.clear();
        closed_ = false;
    }

    bool popLine(std::string& out, long timeoutMs) {
        std::unique_lock<std::mutex> lock(mu_);
        if (timeoutMs <= 0) {
            if (lines_.empty()) return false;
        } else {
            cv_.wait_for(lock, std::chrono::milliseconds(timeoutMs),
                         [this] { return !lines_.empty() || closed_; });
            if (lines_.empty()) return false;
        }
        out = std::move(lines_.front());
        lines_.pop_front();
        return true;
    }

protected:
    int_type overflow(int_type ch) override {
        if (ch == traits_type::eof()) return traits_type::not_eof(ch);
        char c = traits_type::to_char_type(ch);
        if (c == '\n') {
            flushLine();
        } else if (c != '\r') {
            std::lock_guard<std::mutex> lock(mu_);
            partial_.push_back(c);
        }
        return ch;
    }

    std::streamsize xsputn(const char* s, std::streamsize count) override {
        std::lock_guard<std::mutex> lock(mu_);
        for (std::streamsize i = 0; i < count; ++i) {
            char c = s[i];
            if (c == '\n') {
                lines_.push_back(std::move(partial_));
                partial_.clear();
                cv_.notify_all();
            } else if (c != '\r') {
                partial_.push_back(c);
            }
        }
        return count;
    }

    int sync() override {
        return 0;
    }

private:
    void flushLine() {
        {
            std::lock_guard<std::mutex> lock(mu_);
            lines_.push_back(std::move(partial_));
            partial_.clear();
        }
        cv_.notify_all();
    }

    std::mutex mu_;
    std::condition_variable cv_;
    std::deque<std::string> lines_;
    std::string partial_;
    bool closed_ = false;
};

std::mutex gLifecycleMu;
std::thread gEngineThread;
std::atomic<bool> gRunning{false};
std::once_flag gStaticInitOnce;

QueueInStreamBuf gInBuf;
QueueOutStreamBuf gOutBuf;
std::streambuf* gOrigCin = nullptr;
std::streambuf* gOrigCout = nullptr;

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_chessbridge_mobile_engine_StockfishJni_nativeStart(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jBinaryDir
) {
    std::lock_guard<std::mutex> lock(gLifecycleMu);
    if (gRunning.load()) {
        return JNI_TRUE;
    }

    const char* rawDir = jBinaryDir ? env->GetStringUTFChars(jBinaryDir, nullptr) : nullptr;
    std::string binPath = rawDir ? std::string(rawDir) + "/stockfish" : "stockfish";
    if (rawDir) {
        env->ReleaseStringUTFChars(jBinaryDir, rawDir);
    }

    if (gEngineThread.joinable()) {
        gEngineThread.join();
    }

    gInBuf.reset();
    gOutBuf.reset();

    if (!gOrigCin) gOrigCin = std::cin.rdbuf();
    if (!gOrigCout) gOrigCout = std::cout.rdbuf();
    std::cin.rdbuf(&gInBuf);
    std::cout.rdbuf(&gOutBuf);
    std::cin.clear();
    std::cout.clear();

    gRunning.store(true);
    gEngineThread = std::thread([binPath]() {
        try {
            std::call_once(gStaticInitOnce, []() {
                Stockfish::Attacks::init();
                Stockfish::Position::init();
            });

            std::vector<char> arg0(binPath.begin(), binPath.end());
            arg0.push_back('\0');
            char* argv[] = {arg0.data(), nullptr};

            Stockfish::CommandLine cli(1, argv);
            auto uci = std::make_unique<Stockfish::UCIEngine>(std::move(cli));
            Stockfish::Tune::init(uci->engine_options());

            LOGI("Stockfish UCI loop starting (dir=%s)", binPath.c_str());
            uci->loop();
            LOGI("Stockfish UCI loop exited cleanly");
        } catch (const std::exception& ex) {
            LOGE("Stockfish exception: %s", ex.what());
        } catch (...) {
            LOGE("Stockfish unknown exception");
        }
        gOutBuf.close();
        gRunning.store(false);
    });

    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_chessbridge_mobile_engine_StockfishJni_nativeSendCommand(
    JNIEnv* env,
    jobject /* thiz */,
    jstring jCmd
) {
    if (!gRunning.load() || !jCmd) return JNI_FALSE;
    const char* raw = env->GetStringUTFChars(jCmd, nullptr);
    if (!raw) return JNI_FALSE;
    std::string cmd(raw);
    env->ReleaseStringUTFChars(jCmd, raw);
    gInBuf.pushLine(cmd);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_chessbridge_mobile_engine_StockfishJni_nativeReadLine(
    JNIEnv* env,
    jobject /* thiz */,
    jlong timeoutMs
) {
    std::string line;
    if (!gOutBuf.popLine(line, static_cast<long>(timeoutMs))) {
        return nullptr;
    }
    return env->NewStringUTF(line.c_str());
}

JNIEXPORT void JNICALL
Java_com_chessbridge_mobile_engine_StockfishJni_nativeStop(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    std::lock_guard<std::mutex> lock(gLifecycleMu);
    if (gRunning.load()) {
        gInBuf.pushLine("stop");
        gInBuf.pushLine("quit");
        gInBuf.close();
    }
    if (gEngineThread.joinable()) {
        gEngineThread.join();
    }
    gOutBuf.close();
    if (gOrigCin) std::cin.rdbuf(gOrigCin);
    if (gOrigCout) std::cout.rdbuf(gOrigCout);
    gRunning.store(false);
}

}  // extern "C"
