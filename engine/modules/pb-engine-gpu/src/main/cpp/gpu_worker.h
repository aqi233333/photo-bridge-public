#pragma once

#include <chrono>
#include <exception>
#include <functional>
#include <memory>
#include <thread>

namespace pb::gpu {

class Worker {
public:
    struct Job {
        std::function<void()> run;
        std::function<void()> cancel;
        std::function<void(std::exception_ptr)> failed;
    };
    Worker(std::function<void()> start = {}, std::function<void()> finish = {});
    ~Worker();
    Worker(const Worker&) = delete;
    Worker& operator=(const Worker&) = delete;
    bool post(Job job);
    void requestStop(bool drain);
    bool close(std::chrono::milliseconds timeout, bool drain = true);
    bool isCurrent() const;
private:
    struct State;
    std::shared_ptr<State> state_;
    std::thread thread_;
    static void loop(const std::shared_ptr<State>& state);
};

}
