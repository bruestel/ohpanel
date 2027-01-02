#include "appdisplay/S3Update.h"

#include <cmath>

namespace appdisplay::s3 {
namespace {

constexpr int kScreen = 480, kTitle = 226, kNote = 312, kBarH = 6;
constexpr int kText1 = 1, kText3 = 3;   // the design's fonts
constexpr double kUnit = 1.25, kMarkX = (kScreen - 64 * kUnit) / 2, kMarkY = 120;
constexpr uint32_t kOrange = 0xE64A19, kPeach = 0xF3A486, kWhite = 0xFFFFFF, kDim = 0x8C8C8C, kTrack = 0x303030;

struct Words {
  char language[3];
  const char *update, *saving, *note;
};
constexpr Words kWords[] = {   // the first one for all others
    {"en", "Updating", "Saving", "Do not switch off"},
    {"de", "Update läuft", "Wird gespeichert", "Nicht ausschalten"},
    {"fr", "Mise à jour", "Enregistrement", "Ne pas éteindre"},
    {"es", "Actualizando", "Guardando", "No apagar"},
    {"it", "Aggiornamento", "Salvataggio", "Non spegnere"},
    {"nl", "Bijwerken", "Opslaan", "Niet uitschakelen"},
    {"pt", "A atualizar", "A guardar", "Não desligar"},
    {"da", "Opdaterer", "Gemmer", "Sluk ikke"},
    {"sv", "Uppdaterar", "Sparar", "Stäng inte av"},
    {"nb", "Oppdaterer", "Lagrer", "Ikke slå av"},
    {"fi", "Päivitetään", "Tallennetaan", "Älä sammuta"},
    {"bg", "Обновяване", "Запазване", "Не изключвайте"},
    {"cs", "Aktualizace", "Ukládání", "Nevypínejte"},
    {"el", "Ενημέρωση", "Αποθήκευση", "Μην το σβήσετε"},
    {"et", "Uuendamine", "Salvestamine", "Ära lülita välja"},
    {"ga", "Á nuashonrú", "Á shábháil", "Ná múch é"},
    {"hr", "Ažuriranje", "Spremanje", "Ne isključujte"},
    {"hu", "Frissítés", "Mentés", "Ne kapcsolja ki"},
    {"lt", "Naujinama", "Įrašoma", "Neišjunkite"},
    {"lv", "Atjaunina", "Saglabā", "Neizslēdziet"},
    {"mt", "Aġġornament", "Issejvjar", "Titfihx"},
    {"pl", "Aktualizacja", "Zapisywanie", "Nie wyłączaj"},
    {"ro", "Actualizare", "Se salvează", "Nu opriți"},
    {"sk", "Aktualizácia", "Ukladanie", "Nevypínajte"},
    {"sl", "Posodabljanje", "Shranjevanje", "Ne izklapljajte"},
    {"uk", "Оновлення", "Збереження", "Не вимикайте"},
};

}  // namespace

S3Update::S3Update(S3LVGLRenderer &renderer, lv_obj_t *layer, const std::string &language, bool saving) : root_(lv_obj_create(layer)) {
  const auto place = [](lv_obj_t *made, double x, double y, double w, double h, double round, uint32_t colour) {
    lv_obj_remove_style_all(made);
    lv_obj_remove_flag(made, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_set_pos(made, std::lround(x), std::lround(y));
    lv_obj_set_size(made, std::lround(w), std::lround(h));
    lv_obj_set_style_radius(made, std::lround(round), 0);
    lv_obj_set_style_bg_color(made, lv_color_hex(colour), 0);
    lv_obj_set_style_bg_opa(made, LV_OPA_COVER, 0);
  };
  place(root_, 0, 0, kScreen, kScreen, 0, 0x000000);

  // the mark as in logo/ohpanel-logo.svg
  struct Box {
    double x, y, w, h, round;
    uint32_t colour;
  };
  for (const Box &b : {Box{2, 2, 60, 60, 14, kOrange}, Box{9, 9, 46, 30.7, 3.5, kWhite}, Box{14, 15, 14, 4, 2, kOrange},
                       Box{14, 22, 22, 3, 1.5, kPeach}, Box{14, 28, 17, 3, 1.5, kPeach}, Box{9, 44, 22, 11, 3.5, kWhite},
                       Box{33, 44, 22, 11, 3.5, kWhite}, Box{15, 51.5, 10, 1.8, 0.9, kOrange}, Box{39, 51.5, 10, 1.8, 0.9, kPeach}})
    place(lv_obj_create(root_), kMarkX + b.x * kUnit, kMarkY + b.y * kUnit, b.w * kUnit, b.h * kUnit, b.round * kUnit, b.colour);

  const Words *words = kWords;
  for (const Words &w : kWords)
    if (language == w.language)
      words = &w;
  const auto write = [&](const char *text, int y, int font, uint32_t colour) {
    lv_obj_t *made = lv_label_create(root_);
    const lv_font_t *face = renderer.text_font(font);
    lv_obj_set_style_text_font(made, face ? face : LV_FONT_DEFAULT, 0);
    lv_obj_set_style_text_color(made, lv_color_hex(colour), 0);
    lv_obj_set_style_text_align(made, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_set_pos(made, 0, y);
    lv_obj_set_width(made, kScreen);
    lv_label_set_text(made, text);
  };
  write(saving ? words->saving : words->update, kTitle, kText3, kWhite);
  write(words->note, kNote, kText1, kDim);
  place(lv_obj_create(root_), (kScreen - kBarW) / 2, kBarY, kBarW, kBarH, 0, kTrack);
}

void S3Update::remove() { lv_obj_delete(root_); }

}  // namespace appdisplay::s3
