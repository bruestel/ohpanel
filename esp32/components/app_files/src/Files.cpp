#include "appfiles/Files.h"

#include <esp_heap_caps.h>
#include <esp_log.h>
#include <esp_partition.h>
#include <esp_rom_crc.h>
#include <esp_vfs_fat.h>
#include <wear_levelling.h>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <mutex>
#include <sys/stat.h>
#include <unistd.h>

namespace appfiles {
namespace {

constexpr const char *TAG = "files";
constexpr const char *kLabel = "files";
constexpr const char *kRoot = "/files";
constexpr const char *kPart = "/files/new.tmp";   // being written; its name once it is whole
constexpr size_t kCluster = 4096;
constexpr size_t kSpare = 128 * 1024;   // of the memory, for all others while a picture is held

std::mutex g_lock;
wl_handle_t g_wl = WL_INVALID_HANDLE;
std::function<void(int)> g_told;
std::function<void()> g_short;   // set once, before the web interface is there

const char *extension(Kind) { return "bg"; }

size_t expected(Kind) { return kBackgroundBytes; }

std::string id_of(uint32_t checksum) {
  char id[9];
  std::snprintf(id, sizeof id, "%08x", static_cast<unsigned>(checksum));
  return id;
}

std::string id_of(const uint8_t *data, size_t size) { return id_of(esp_rom_crc32_le(0, data, size)); }

std::string id_of(const Pieces &data) {
  uint32_t checksum = 0;
  for (size_t i = 0; i < data.parts.size(); i++)
    checksum = esp_rom_crc32_le(checksum, data.parts[i].get(), data.length(i));
  return id_of(checksum);
}

// An id as add() makes them: nothing else becomes a path.
bool valid(const std::string &id) {
  return id.size() == 8 && std::all_of(id.begin(), id.end(), [](char c) {
           return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
         });
}

std::string path_of(Kind kind, const std::string &id) { return std::string(kRoot) + "/" + id + "." + extension(kind); }

size_t size_of(const std::string &path) {
  struct stat st {};
  return stat(path.c_str(), &st) == 0 ? static_cast<size_t>(st.st_size) : 0;
}

void space_now(size_t &total, size_t &free) {
  uint64_t t = 0, f = 0;
  if (g_wl == WL_INVALID_HANDLE || esp_vfs_fat_info(kRoot, &t, &f) != ESP_OK)
    t = f = 0;
  total = static_cast<size_t>(t);
  free = static_cast<size_t>(f);
}

bool fits_now(size_t size) {
  size_t total, free;
  space_now(total, free);
  return (size + kCluster - 1) / kCluster * kCluster <= free;
}

// The file whole and as it was stored, else nothing.
Read read_now(Kind kind, const std::string &id, std::vector<uint8_t> &out) {
  const size_t size = expected(kind);
  const std::string path = path_of(kind, id);
  if (size_of(path) != size)
    return Read::Missing;
  // tried: a vector without memory aborts
  void *const there = heap_caps_malloc(size, MALLOC_CAP_SPIRAM);
  heap_caps_free(there);
  if (!there) {
    ESP_LOGW(TAG, "%s: no block of memory for it", id.c_str());
    return Read::NoMemory;
  }
  FILE *f = std::fopen(path.c_str(), "rb");
  if (!f)
    return Read::Missing;
  std::setvbuf(f, nullptr, _IONBF, 0);
  out.resize(size);
  const bool ok = std::fread(out.data(), 1, size, f) == size;
  std::fclose(f);
  if (ok && id_of(out.data(), size) == id)
    return Read::Ok;
  ESP_LOGE(TAG, "%s: damaged", id.c_str());
  out.clear();
  return Read::Missing;
}

Read read_now(Kind kind, const std::string &id, Pieces &out) {
  const std::string path = path_of(kind, id);
  if (size_of(path) != expected(kind))
    return Read::Missing;
  if (!out.make(expected(kind)))
    return Read::NoMemory;
  FILE *f = std::fopen(path.c_str(), "rb");
  if (!f)
    return Read::Missing;
  std::setvbuf(f, nullptr, _IONBF, 0);
  bool ok = true;
  for (size_t i = 0; ok && i < out.parts.size(); i++)
    ok = std::fread(out.parts[i].get(), 1, out.length(i), f) == out.length(i);
  std::fclose(f);
  if (ok && id_of(out) == id)
    return Read::Ok;
  ESP_LOGE(TAG, "%s: damaged", id.c_str());
  return Read::Missing;
}

// Whether the file is as it was stored, a piece of it in memory at a time.
bool sound_now(Kind kind, const std::string &id) {
  const std::string path = path_of(kind, id);
  Pieces piece;
  FILE *f = size_of(path) == expected(kind) && piece.make(Pieces::kPiece) ? std::fopen(path.c_str(), "rb") : nullptr;
  if (!f)
    return false;
  std::setvbuf(f, nullptr, _IONBF, 0);
  uint32_t checksum = 0;
  while (const size_t got = std::fread(piece.parts[0].get(), 1, Pieces::kPiece, f))
    checksum = esp_rom_crc32_le(checksum, piece.parts[0].get(), got);
  std::fclose(f);
  return id_of(checksum) == id;
}

std::vector<File> list_now() {
  std::vector<File> out;
  DIR *dir = ready() ? opendir(kRoot) : nullptr;
  if (!dir)
    return out;
  while (const dirent *e = readdir(dir)) {
    std::string name = e->d_name;   // FAT's short names come in capitals
    std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return std::tolower(c); });
    const size_t dot = name.find('.');
    if (dot == std::string::npos || !valid(name.substr(0, dot)) || name.substr(dot + 1) != extension(Kind::Background))
      continue;
    const std::string id = name.substr(0, dot);
    out.push_back({id, Kind::Background, size_of(path_of(Kind::Background, id))});
  }
  closedir(dir);
  std::sort(out.begin(), out.end(), [](const File &a, const File &b) { return a.id < b.id; });
  return out;
}

/* After the power went out while a file was written or removed, FAT can keep blocks of no file as taken. There is no room
   for that beside two pictures: all anew. Only with no file left that is needed. */
void format_now() {
  ESP_LOGW(TAG, "Blocks of no file are taken: formatted anew");
  if (const esp_err_t err = esp_vfs_fat_spiflash_format_rw_wl(kRoot, kLabel); err != ESP_OK)
    ESP_LOGE(TAG, "Not formatted: %s", esp_err_to_name(err));
}

/* To be made without g_lock: who shows that it is written may be waiting for that himself. */
struct Writing {
  Writing() { at(0); }
  ~Writing() { at(-1); }
  void at(int percent) const { if (g_told) g_told(percent); }
};

}  // namespace

bool Pieces::make(size_t bytes) {
  parts.clear();
  size = 0;
  if (bytes > kPiece && heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < bytes + kSpare)
    return false;
  size = bytes;
  for (size_t at = 0; at < bytes; at += kPiece) {
    parts.emplace_back(static_cast<uint8_t *>(heap_caps_malloc(std::min(kPiece, bytes - at), MALLOC_CAP_SPIRAM)), heap_caps_free);
    if (!parts.back()) {
      parts.clear();
      size = 0;
      return false;
    }
  }
  return true;
}

bool begin() {
  std::lock_guard lock(g_lock);
  if (g_wl != WL_INVALID_HANDLE)
    return true;
  if (!esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_FAT, kLabel)) {
    ESP_LOGW(TAG, "No partition for files: an older partition table, flash the panel over USB once");
    return false;
  }
  esp_vfs_fat_mount_config_t config = {};
  config.format_if_mount_failed = true;
  config.max_files = 3;
  config.allocation_unit_size = kCluster;
  if (const esp_err_t err = esp_vfs_fat_spiflash_mount_rw_wl(kRoot, kLabel, &config, &g_wl); err != ESP_OK) {
    ESP_LOGE(TAG, "Not mounted: %s", esp_err_to_name(err));
    g_wl = WL_INVALID_HANDLE;
    return false;
  }
  unlink(kPart);   // of an upload the power went out on
  size_t total, free;
  space_now(total, free);
  ESP_LOGI(TAG, "%u KB, %u KB free", static_cast<unsigned>(total / 1024), static_cast<unsigned>(free / 1024));
  return true;
}

bool ready() { return g_wl != WL_INVALID_HANDLE; }

std::vector<File> list() {
  std::lock_guard lock(g_lock);
  return list_now();
}

void space(size_t &total, size_t &free) {
  std::lock_guard lock(g_lock);
  space_now(total, free);
}

bool fits(size_t size) {
  std::lock_guard lock(g_lock);
  return ready() && fits_now(size);
}

std::string add(Kind kind, const Pieces &data, const std::string &in_use, std::string *error) {
  const size_t size = data.size;
  std::unique_lock lock(g_lock);
  if (!ready()) {
    *error = "no storage for files";
    return {};
  }
  if (size != expected(kind)) {
    *error = "not a picture of 480 x 480 in the display's format";
    return {};
  }
  const std::string id = id_of(data), path = path_of(kind, id);
  if (size_of(path) == size && sound_now(kind, id))
    return id;
  lock.unlock();
  const Writing writing;
  const std::lock_guard again(g_lock);
  unlink(path.c_str());   // a damaged one
  for (const File &f : list_now())
    if (f.kind == kind && f.id != in_use)
      unlink(path_of(kind, f.id).c_str());
  unlink(kPart);
  if (in_use.empty() && !fits_now(size))
    format_now();
  if (!fits_now(size)) {
    *error = "not enough storage left: take the picture off, save, and send the new one again";
    return {};
  }
  FILE *f = std::fopen(kPart, "wb");
  bool ok = f != nullptr;
  if (f) {
    std::setvbuf(f, nullptr, _IONBF, 0);
    for (size_t i = 0; ok && i < data.parts.size(); i++) {
      ok = std::fwrite(data.parts[i].get(), 1, data.length(i), f) == data.length(i);
      writing.at(static_cast<int>((i + 1) * 100 / data.parts.size()));
    }
    ok = ok && fsync(fileno(f)) == 0;
    ok = std::fclose(f) == 0 && ok;
  }
  if (ok) {
    unlink(path.c_str());
    ok = std::rename(kPart, path.c_str()) == 0;
  }
  if (!ok) {
    unlink(kPart);
    *error = "could not be written";
    ESP_LOGE(TAG, "%s: not written", id.c_str());
    return {};
  }
  return id;
}

bool exists(Kind kind, const std::string &id) {
  std::lock_guard lock(g_lock);
  return ready() && valid(id) && size_of(path_of(kind, id)) == expected(kind);
}

Read read(Kind kind, const std::string &id, std::vector<uint8_t> &out) {
  std::lock_guard lock(g_lock);
  out.clear();
  return ready() && valid(id) ? read_now(kind, id, out) : Read::Missing;
}

Read read(Kind kind, const std::string &id, Pieces &out) {
  std::lock_guard lock(g_lock);
  return ready() && valid(id) ? read_now(kind, id, out) : Read::Missing;
}

bool clear() {
  std::unique_lock lock(g_lock);
  const std::vector<File> files = list_now();
  const auto whole = [] { return fits_now(2 * kBackgroundBytes); };
  if (!ready() || (files.empty() && whole()))
    return true;
  lock.unlock();
  const Writing writing;
  const std::lock_guard again(g_lock);
  bool ok = true;
  for (const File &f : files)
    ok = unlink(path_of(f.kind, f.id).c_str()) == 0 && ok;
  if (!ok || !whole()) {
    format_now();
    ok = whole();
  }
  return ok;
}

void on_write(std::function<void(int)> told) {
  std::lock_guard lock(g_lock);
  g_told = std::move(told);
}

void on_short(std::function<void()> asked) { g_short = std::move(asked); }

void ask_for_memory() {
  if (g_short)
    g_short();
}

}  // namespace appfiles
