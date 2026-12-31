#pragma once
#include <string>
#include <vector>
namespace pb::gpu {
std::string sha256(const std::string& bytes);
std::string stageDigest(const std::vector<std::string>& parts);
}
