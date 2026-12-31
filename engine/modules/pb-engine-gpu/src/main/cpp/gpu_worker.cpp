#include "gpu_worker.h"
#include <condition_variable>
#include <deque>
#include <mutex>
#include <stdexcept>
#include <utility>
#include <vector>

namespace pb::gpu {
struct Worker::State {
    std::mutex mutex, joinMutex;
    std::condition_variable changed;
    std::deque<Job> jobs;
    std::function<void()> start, finish, activeCancel;
    std::thread::id owner;
    std::exception_ptr startFailure;
    bool started = false, stopped = false, accepting = true, stopRequested = false, drain = true;
};

Worker::Worker(std::function<void()> start, std::function<void()> finish) : state_(std::make_shared<State>()) {
    state_->start = std::move(start); state_->finish = std::move(finish);
    thread_ = std::thread([state = state_] { loop(state); });
    std::unique_lock<std::mutex> lock(state_->mutex);
    state_->changed.wait(lock, [&] { return state_->started; });
    const auto failure = state_->startFailure;
    lock.unlock();
    if (failure) { thread_.join(); std::rethrow_exception(failure); }
}
Worker::~Worker() {
    requestStop(false);
    std::lock_guard<std::mutex> lock(state_->joinMutex);
    if (thread_.joinable()) thread_.detach();
}
bool Worker::post(Job job) {
    if (!job.run) throw std::invalid_argument("Native worker requires a runnable job");
    {
        std::lock_guard<std::mutex> lock(state_->mutex);
        if (!state_->accepting) return false;
        state_->jobs.push_back(std::move(job));
    }
    state_->changed.notify_all();
    return true;
}
void Worker::requestStop(bool drain) {
    std::deque<Job> cancelled;
    std::function<void()> active;
    {
        std::lock_guard<std::mutex> lock(state_->mutex);
        state_->accepting = false; state_->stopRequested = true;
        state_->drain = state_->drain && drain;
        if (!state_->drain) { cancelled.swap(state_->jobs); active = state_->activeCancel; }
    }
    for (auto& job : cancelled) { try { if (job.cancel) job.cancel(); } catch (...) {} }
    try { if (active) active(); } catch (...) {}
    state_->changed.notify_all();
}
bool Worker::close(std::chrono::milliseconds timeout, bool drain) {
    requestStop(drain);
    std::unique_lock<std::mutex> lock(state_->mutex);
    if (state_->owner == std::this_thread::get_id()) return false;
    const bool stopped = state_->changed.wait_for(lock, timeout, [&] { return state_->stopped; });
    lock.unlock();
    if (stopped) {
        std::lock_guard<std::mutex> joinLock(state_->joinMutex);
        if (thread_.joinable()) thread_.join();
    }
    return stopped;
}
bool Worker::isCurrent() const {
    std::lock_guard<std::mutex> lock(state_->mutex);
    return state_->owner == std::this_thread::get_id();
}
void Worker::loop(const std::shared_ptr<State>& state) {
    bool initialized = false;
    try {
        if (state->start) state->start();
        initialized = true;
    } catch (...) { state->startFailure = std::current_exception(); }
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        state->owner = std::this_thread::get_id(); state->started = true;
        if (!initialized) { state->accepting = false; state->stopRequested = true; }
    }
    state->changed.notify_all();
    if (initialized) {
        while (true) {
            Job job;
            {
                std::unique_lock<std::mutex> lock(state->mutex);
                state->changed.wait(lock, [&] { return state->stopRequested || !state->jobs.empty(); });
                if (state->stopRequested && (!state->drain || state->jobs.empty())) break;
                job = std::move(state->jobs.front()); state->jobs.pop_front(); state->activeCancel = job.cancel;
            }
            try { job.run(); }
            catch (...) { try { if (job.failed) job.failed(std::current_exception()); } catch (...) {} }
            {
                std::lock_guard<std::mutex> lock(state->mutex);
                state->activeCancel = {};
            }
        }
        try { if (state->finish) state->finish(); } catch (...) {}
    }
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        state->stopped = true;
    }
    state->changed.notify_all();
}
}
