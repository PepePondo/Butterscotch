#include "runtime_font.h"
#include "log.h"
#include "utils.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

#define STB_TRUETYPE_IMPLEMENTATION
#define STBTT_STATIC
#if defined(__GNUC__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#endif
#include "../vendor/stb/truetype/stb_truetype.h"
#if defined(__GNUC__)
#pragma GCC diagnostic pop
#endif

// A texture this size fits every phone. Fonts with more characters than fit keep the first ones, which is where the alphabets are.
#define ATLAS_WIDTH 2048
#define ATLAS_MAX_HEIGHT 4096
#define GLYPH_GAP 1

// stb_truetype trusts the offsets in the file, so at least the table directory has to be inside it.
static bool looksWhole(const uint8_t* file, int32_t fileSize, int32_t start) {
    if (0 > start || 12 > fileSize || start > fileSize - 12) return false;
    int32_t tables = (file[start + 4] << 8) | file[start + 5];
    if (start + 12 + tables * 16 > fileSize) return false;
    repeat(tables, i) {
        const uint8_t* entry = file + start + 12 + i * 16;
        uint64_t offset = ((uint64_t) entry[8] << 24) | ((uint64_t) entry[9] << 16) | ((uint64_t) entry[10] << 8) | entry[11];
        uint64_t length = ((uint64_t) entry[12] << 24) | ((uint64_t) entry[13] << 16) | ((uint64_t) entry[14] << 8) | entry[15];
        if (offset + length > (uint64_t) fileSize) return false;
    }
    return true;
}

int32_t RuntimeFont_add(Renderer* renderer, DataWin* dw, const uint8_t* file, int32_t fileSize, const char* name, float size, bool bold, bool italic, int32_t first, int32_t last) {
    if (renderer == nullptr || renderer->vtable->createTexture == nullptr) return -1;
    stbtt_fontinfo info;
    int32_t start = 4 > fileSize ? -1 : stbtt_GetFontOffsetForIndex(file, 0);
    if (!looksWhole(file, fileSize, start) || !stbtt_InitFont(&info, file, start)) return -1;

    float pixels = (size > 0.0f ? size : 12.0f) * 96.0f / 72.0f;
    float scale = stbtt_ScaleForMappingEmToPixels(&info, pixels);
    int ascent, descent, lineGap;
    stbtt_GetFontVMetrics(&info, &ascent, &descent, &lineGap);
    int32_t baseline = (int32_t) ceilf((float) ascent * scale);
    int32_t cellHeight = baseline + (int32_t) ceilf((float) -descent * scale);
    if (1 > cellHeight || cellHeight > ATLAS_MAX_HEIGHT) return -1;

    if (0 > first) first = 0;
    if (last > 0xFFFF) last = 0xFFFF;
    if (first > last) return -1;

    // Place the characters first, so that the texture is only as high as it needs to be.
    FontGlyph* glyphs = (FontGlyph*) safeCalloc((size_t) (last - first + 1), sizeof(FontGlyph));
    uint32_t count = 0;
    int32_t penX = 0, penY = 0;
    bool full = false;
    for (int32_t c = first; last >= c; c++) {
        int index = stbtt_FindGlyphIndex(&info, c);
        if (index == 0) continue;
        int advance, bearing, x0, y0, x1, y1;
        stbtt_GetGlyphHMetrics(&info, index, &advance, &bearing);
        stbtt_GetGlyphBitmapBox(&info, index, scale, scale, &x0, &y0, &x1, &y1);
        int32_t width = x1 - x0;
        if (width >= ATLAS_WIDTH) continue;
        if (penX + width > ATLAS_WIDTH) {
            penX = 0;
            penY += cellHeight + GLYPH_GAP;
        }
        if (penY + cellHeight > ATLAS_MAX_HEIGHT) {
            full = true;
            break;
        }
        FontGlyph* glyph = &glyphs[count++];
        glyph->character = (uint16_t) c;
        glyph->sourceX = (uint16_t) penX;
        glyph->sourceY = (uint16_t) penY;
        glyph->sourceWidth = (uint16_t) width;
        glyph->sourceHeight = (uint16_t) cellHeight;
        glyph->shift = (int16_t) lroundf((float) advance * scale);
        glyph->offset = (int16_t) x0;
        penX += width + GLYPH_GAP;
    }
    if (count == 0) {
        free(glyphs);
        return -1;
    }

    int32_t height = penY + cellHeight;
    uint8_t* coverage = (uint8_t*) safeCalloc((size_t) ATLAS_WIDTH * (size_t) height, 1);
    repeat(count, i) {
        FontGlyph* glyph = &glyphs[i];
        int index = stbtt_FindGlyphIndex(&info, glyph->character);
        int x0, y0, x1, y1;
        stbtt_GetGlyphBitmapBox(&info, index, scale, scale, &x0, &y0, &x1, &y1);
        // Some characters reach over the line's height; what's outside would land in another row.
        int32_t top = baseline + y0;
        if (0 > top) top = 0;
        int32_t rows = y1 - y0;
        if (rows > cellHeight - top) rows = cellHeight - top;
        if (0 >= rows || glyph->sourceWidth == 0) continue;
        stbtt_MakeGlyphBitmap(&info, coverage + (size_t) (glyph->sourceY + top) * ATLAS_WIDTH + glyph->sourceX, glyph->sourceWidth, rows, ATLAS_WIDTH, scale, scale, index);
    }
    uint8_t* rgba = (uint8_t*) safeMalloc((size_t) ATLAS_WIDTH * (size_t) height * 4);
    size_t pixelCount = (size_t) ATLAS_WIDTH * (size_t) height;
    for (size_t i = 0; pixelCount > i; i++) {
        rgba[i * 4] = rgba[i * 4 + 1] = rgba[i * 4 + 2] = 255;
        rgba[i * 4 + 3] = coverage[i];
    }
    free(coverage);
    int32_t tpagIndex = renderer->vtable->createTexture(renderer, ATLAS_WIDTH, height, rgba);
    free(rgba);
    if (0 > tpagIndex) {
        free(glyphs);
        return -1;
    }

    uint32_t fontIndex = dw->font.count++;
    dw->font.fonts = (Font*) safeRealloc(dw->font.fonts, dw->font.count * sizeof(Font));
    Font* font = &dw->font.fonts[fontIndex];
    memset(font, 0, sizeof(Font));
    font->present = true;
    font->name = font->displayName = safeStrdup(name);
    font->emSize = size;
    font->bold = bold;
    font->italic = italic;
    font->rangeStart = (uint16_t) first;
    font->rangeEnd = (uint32_t) last;
    font->antiAliasing = 1;
    font->tpagIndex = tpagIndex;
    font->scaleX = font->scaleY = 1.0f;
    font->glyphCount = count;
    font->glyphs = glyphs;
    font->maxGlyphHeight = (uint32_t) cellHeight;
    font->spriteIndex = -1;
    Font_buildGlyphLUT(font);
    logInfo("Font: added %s, size %g, %u characters from %d to %d, texture %dx%d%s\n", name, size, count, first, last, ATLAS_WIDTH, height, full ? ", more didn't fit" : "");
    return (int32_t) fontIndex;
}
