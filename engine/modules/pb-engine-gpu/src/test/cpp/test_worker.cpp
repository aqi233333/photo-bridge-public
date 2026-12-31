#include "gpu_worker.h"
#include <atomic>
#include <future>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>
using namespace std::chrono_literals;
using pb::gpu::Worker;
static void require(bool value) { if (!value) throw std::runtime_error("worker assertion failed"); }
static void ready(std::future<void>& future) { require(future.wait_for(3s) == std::future_status::ready); future.get(); }
int main(int argc, char** argv) {
    try {
        require(argc == 2);
        const std::string name = argv[1];
        if (name == "fifo") {
            std::thread::id started, finished;
            std::vector<int> order;
            Worker worker([&] { started = std::this_thread::get_id(); }, [&] { finished = std::this_thread::get_id(); });
            require(started != std::this_thread::get_id());
            for (int i = 0; i < 100; ++i) require(worker.post({[&, i] { require(worker.isCurrent()); order.push_back(i); }, {}, {}}));
            require(worker.close(3s)); require(finished == started); require(order.size() == 100);
            for (int i = 0; i < 100; ++i) require(order[i] == i);
            require(!worker.post({[] {}, {}, {}})); require(worker.close(3s));
        } else if (name == "exception") {
            std::atomic<int> failures{0}, ran{0};
            Worker worker;
            worker.post({[] { throw std::runtime_error("expected"); }, {}, [&](std::exception_ptr error) { require(error != nullptr); ++failures; }});
            worker.post({[&] { ++ran; }, {}, {}});
            require(worker.close(3s)); require(failures == 1 && ran == 1);
        } else if (name == "cancel") {
            std::promise<void> entered, release;
            auto waiting = entered.get_future(); auto gate = release.get_future().share();
            std::atomic<int> cancelled{0}, ran{0};
            Worker worker;
            worker.post({[&] { entered.set_value(); gate.wait_for(3s); }, [&] { release.set_value(); }, {}});
            ready(waiting);
            worker.post({[&] { ++ran; }, [&] { ++cancelled; }, {}});
            require(worker.close(3s, false)); require(cancelled == 1 && ran == 0);
        } else if (name == "startup") {
            bool caught = false;
            try { Worker worker([] { throw std::runtime_error("startup"); }); }
            catch (const std::runtime_error&) { caught = true; }
            require(caught);
        } else if (name == "self_close") {
            Worker worker;
            std::promise<void> result; auto future = result.get_future();
            worker.post({[&] { require(!worker.close(3s)); result.set_value(); }, {}, {}});
            ready(future); require(worker.close(3s));
        } else if (name == "timeout") {
            std::promise<void> entered, release; auto waiting = entered.get_future(); auto gate = release.get_future().share();
            Worker worker;
            worker.post({[&] { entered.set_value(); gate.wait_for(3s); }, {}, {}});
            ready(waiting); require(!worker.close(1ms)); release.set_value(); require(worker.close(3s));
        } else if (name == "detached_lifetime") {
            auto entered = std::make_shared<std::promise<void>>(); auto waiting = entered->get_future();
            auto release = std::make_shared<std::promise<void>>(); auto gate = release->get_future().share();
            auto finished = std::make_shared<std::promise<void>>(); auto done = finished->get_future();
            {
                Worker worker({}, [finished] { finished->set_value(); });
                worker.post({[entered, gate] { entered->set_value(); gate.wait_for(3s); }, {}, {}});
                ready(waiting); require(!worker.close(1ms));
            }
            release->set_value(); ready(done);
        } else if (name == "concurrent") {
            Worker worker; std::atomic<int> ran{0}; std::vector<std::thread> producers;
            for (int i = 0; i < 8; ++i) producers.emplace_back([&] {
                for (int n = 0; n < 100; ++n) worker.post({[&] { ++ran; }, {}, {}});
            });
            for (auto& producer : producers) producer.join();
            require(worker.close(3s)); require(ran == 800);
        } else throw std::runtime_error("unknown test");
        return 0;
    } catch (const std::exception& error) { std::cerr << error.what() << '\n'; return 1; }
}
