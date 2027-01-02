/*
   The tones on the ESP32-S3-4848S040: sine tones over I2S to its amplifier (NS4168) and the speaker connected to it,
   where the settings say there is one (appcfg::Connector). A task of its own plays the notes, so a call only hands
   them over and returns; a tone that comes while another plays cuts it off. The same names as the NSPanel's buzzer.
*/
#pragma once

#include <cstdint>
#include <vector>

namespace buzzer {

struct Note {
  uint16_t hz;  // 0: a pause
  uint16_t ms;
  uint8_t level = 100;  // % of the volume
};

/* Sets up I2S and the task. False without a speaker in the settings; play() then does nothing. */
bool begin();

/* Plays the notes at `volume` (1 to 100; 0 plays nothing), each at its level of it. */
void play(const std::vector<Note> &notes, int volume);

/* Stops what plays. */
void stop();

}  // namespace buzzer
