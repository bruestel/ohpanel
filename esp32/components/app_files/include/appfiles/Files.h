/*
   Files of one's own on the "files" partition: the background picture. Each is named by the
   checksum of its bytes, so one that was cut off or went bad is known by its name.
*/

#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace appfiles {

enum class Kind : uint8_t { Background };

inline constexpr int kBackgroundSide = 480;
inline constexpr size_t kBackgroundBytes = kBackgroundSide * kBackgroundSide * 2;   // RGB565, as the display takes it

struct File {
  std::string id;
  Kind kind;
  size_t size;
};

/* A file's bytes in pieces of eight rows: with many pages kept for swiping no block of 460 KB is left in one. */
struct Pieces {
  static constexpr size_t kPiece = 8 * kBackgroundSide * 2;
  std::vector<std::unique_ptr<uint8_t, void (*)(void *)>> parts;
  size_t size = 0;
  bool make(size_t bytes);   // room for so many; false: not enough memory, or too little left for the others
  size_t length(size_t part) const { return part + 1 < parts.size() ? kPiece : size - part * kPiece; }
};

/* Whether there is a partition for them: a panel flashed with an older table has none until it is flashed over USB. */
bool begin();
bool ready();

std::vector<File> list();
void space(size_t &total, size_t &free);   // in bytes, as files can use it
bool fits(size_t size);

/* Stores it, whole or not at all: its id, the same for the same bytes; empty and why. All others of its kind go but
   `in_use`, the saved configuration's. */
std::string add(Kind kind, const Pieces &data, const std::string &in_use, std::string *error);
bool exists(Kind kind, const std::string &id);
enum class Read { Ok, Missing, NoMemory };   // Missing: not there, or not what was stored
Read read(Kind kind, const std::string &id, std::vector<uint8_t> &out);   // in one block
Read read(Kind kind, const std::string &id, Pieces &out);
bool clear();

/* Told before the flash is written, how far it is in percent, and after (-1): the display cannot be fed meanwhile. */
void on_write(std::function<void(int percent)> told);
/* Memory is short for a file's bytes: who can spare some is asked for it, and gives it a moment later. */
void on_short(std::function<void()> asked);
void ask_for_memory();

}  // namespace appfiles
