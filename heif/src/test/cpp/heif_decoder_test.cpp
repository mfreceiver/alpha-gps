#include "heif_decoder.h"
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void require(bool value, const char* message) { if (!value) throw std::runtime_error(message); }
template<typename F> void rejects(F action) {
    bool failed = false;
    try { action(); } catch (const std::exception&) { failed = true; }
    require(failed, "Invalid input was accepted");
}
void verifyRed(const alpha::Image& image, int width, int height) {
    require(heif_image_get_primary_width(image.get()) == width, "Wrong image width");
    require(heif_image_get_primary_height(image.get()) == height, "Wrong image height");
    int stride = 0;
    const auto* pixels = heif_image_get_plane_readonly(image.get(), heif_channel_interleaved, &stride);
    require(pixels && stride >= width * 4, "Missing RGB pixels");
    const auto* center = pixels + (height / 2) * stride + (width / 2) * 4;
    require(center[0] > 240 && center[1] < 15 && center[2] < 15 && center[3] == 255, "Incorrect decoded colours");
}
}

int main(int argc, char** argv) {
    try {
        require(argc == 2, "Supply fixture directory");
        const std::string file = std::string(argv[1]) + "/red-422-10bit.hif";
        const std::string rotated = std::string(argv[1]) + "/red-422-10bit-rotated.hif";
        const auto neverCancel = [] { return false; };
        const auto memory = 128ULL * 1024 * 1024;
        verifyRed(alpha::decodeHeif(file.c_str(), nullptr, 0, 0, memory, neverCancel), 128, 64);
        verifyRed(alpha::decodeHeif(rotated.c_str(), nullptr, 0, 0, memory, neverCancel), 64, 128);
        const auto exif = alpha::readHeifExif(file.c_str());
        require(exif.size() > 6 && std::string(exif.begin(), exif.begin() + 4) == "Exif", "Missing EXIF header");
        require(std::string(exif.begin(), exif.end()).find("Alpha GPS test") != std::string::npos, "Missing camera metadata");
        std::ifstream input(file, std::ios::binary);
        std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(input)), {});
        verifyRed(alpha::decodeHeif(nullptr, bytes.data(), bytes.size(), 640, memory, neverCancel), 128, 64);
        std::ifstream previewInput(std::string(argv[1]) + "/red-422-preview.hif", std::ios::binary);
        std::vector<uint8_t> previewBytes((std::istreambuf_iterator<char>(previewInput)), {});
        require(!previewBytes.empty(), "Missing preview fixture");
        verifyRed(alpha::decodeHeif(nullptr, previewBytes.data(), previewBytes.size(), 640, memory, neverCancel), 640, 320);
        verifyRed(alpha::decodeHeif(nullptr, previewBytes.data(), previewBytes.size(), 2048, memory, neverCancel), 2048, 1024);
        rejects([&] { alpha::decodeHeif(nullptr, bytes.data(), 20, 0, memory, neverCancel); });
        rejects([&] { alpha::decodeHeif(file.c_str(), nullptr, 0, 0, 1, neverCancel); });
        rejects([&] { alpha::decodeHeif(file.c_str(), nullptr, 0, 0, memory, [] { return true; }); });
        // A 2x2 grid: libheif asks before each tile and finishes the tile it has begun before stopping.
        const std::string grid = std::string(argv[1]) + "/red-422-grid.hif";
        int asks = 0;
        std::vector<int> finished;
        std::string failure;
        const auto record = [&](int decoded, int total) {
            require(total == 4, "Wrong tile total");
            finished.push_back(decoded);
        };
        try {
            alpha::decodeHeif(grid.c_str(), nullptr, 0, 0, memory, [&] { return ++asks == 3; }, record);
        } catch (const std::exception& error) { failure = error.what(); }
        require(asks == 3 && (finished == std::vector<int>{1, 2}) && failure == "HEIF decode error 12/0",
                "Cancellation must stop a grid after the tile it had begun");
        asks = 0;
        finished.clear();
        verifyRed(alpha::decodeHeif(grid.c_str(), nullptr, 0, 0, memory, [&] { ++asks; return false; }, record), 256, 128);
        require(asks == 6 && (finished == std::vector<int>{1, 2, 3, 4}), "Wrong checks or progress for a whole grid");
        asks = 0;
        finished.clear();
        verifyRed(alpha::decodeHeif(file.c_str(), nullptr, 0, 0, memory, [&] { ++asks; return false; }, record), 128, 64);
        require(asks == 2 && finished.empty(), "Single images must not report grid progress");
        std::cout
                << "10-bit 4:2:2 file/memory decode, thumbnails, previews, colours, rotation, malformed input, limits, "
                   "cancellation, grid progress passed\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
