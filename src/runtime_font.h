#ifndef _BS_RUNTIME_FONT_H_
#define _BS_RUNTIME_FONT_H_

#include "data_win.h"
#include "renderer.h"

// Adds a font from the bytes of a .ttf or .otf file, for font_add: the characters from first to last that the file has are drawn into a
// texture, and the font then works like one from data.win. size is in points, as in GameMaker.
// Returns the new font's index, or -1 when the file isn't a font or the renderer can't make textures.
int32_t RuntimeFont_add(Renderer* renderer, DataWin* dw, const uint8_t* file, int32_t fileSize, const char* name, float size, bool bold, bool italic, int32_t first, int32_t last);

#endif
