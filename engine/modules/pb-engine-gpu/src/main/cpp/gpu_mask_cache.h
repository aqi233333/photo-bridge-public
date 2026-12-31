#pragma once
#include <cstdint>
#include <functional>
#include <list>
#include <memory>
#include <string>
#include <vector>
namespace pb::gpu {
struct MaskData {int width=0,height=0;std::vector<float> weights;};
class MaskCache {
    struct Entry {std::string key;std::shared_ptr<const MaskData> data;uint64_t bytes;};
    std::list<Entry> entries_;
    uint64_t budget_,bytes_=0;
public:
    explicit MaskCache(uint64_t budget):budget_(budget){}
    std::shared_ptr<const MaskData> get(const std::string& key,const std::function<MaskData()>& build);
    uint64_t bytes() const {return bytes_;}
    size_t size() const {return entries_.size();}
};
}
