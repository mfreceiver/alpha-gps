#pragma once

#include <libheif/heif.h>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <vector>

namespace alpha {
using Image = std::unique_ptr<heif_image, decltype(&heif_image_release)>;
// How many tiles of a grid image the decoder has finished so far; only tests listen.
using TileProgress = std::function<void(int decoded, int total)>;

Image decodeHeif(const char* path, const uint8_t* bytes, size_t length, int maxDimension,
                 uint64_t memoryBudget, const std::function<bool()>& cancelled,
                 const TileProgress& onTilesDecoded = nullptr);
std::vector<uint8_t> readHeifExif(const char* path);
}
