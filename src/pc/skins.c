/* SPDX-License-Identifier: GPL-3.0-or-later */
/* The extra skins' files (skins.h): found, checked, and added to the disc
 * under names of their own, so the game's loads and preloads take them as
 * any other file. */
#include "pc/skins.h"

#include "pc/pc.h"

#include <SDL3/SDL.h>
#include <aurora/dvd.h>
#include <dolphin/dvd.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* PNG, private to this file (as in xr_place.c). */
#define STB_IMAGE_STATIC
#define STB_IMAGE_IMPLEMENTATION
#define STBI_ONLY_PNG
#define STBI_NO_STDIO
#include "pc/stb_image.h"

#define MAX_SKINS 192
/* How much bigger than its stock costume a skin may be. The heap costumes load
 * into grows by the most that takes (pc_skins_heap_extra). */
#define SIZE_SLACK (1024 * 1024)
/* The costumes a fight loads: four players, each up to two fighters. */
#define FIGHT_COSTUMES 8
/* The largest texture side the GameCube's GX takes. */
#define PICTURE_MAX 1024

typedef struct Skin {
    char disc_name[16]; /* "/Sk1FxNr.dat": the first over PlFxNr.dat */
    char path[640];
    size_t size;
    char* symbols; /* the public ones, each NUL-terminated, then an empty one */
    char label[32];
    bool picture_read;
    void* picture; /* RGBA8 texels, NULL without one */
    int width, height;
} Skin;

static Skin s_skins[MAX_SKINS];
static int s_count;
static size_t s_most_over; /* the most a skin outgrows its stock costume by */

const char* pc_skins_dir(void) {
    static char dir[512];
    static bool done;
    if (!done) {
        done = true;
        const char* env = getenv("MELEE_SKINS_DIR");
        if (env != NULL) {
            snprintf(dir, sizeof dir, "%s", env);
        } else {
#if defined(__ANDROID__)
            snprintf(dir, sizeof dir, "%s", "/sdcard/Android/data/dev.melee.game/files/skins");
#else
            char* pref = SDL_GetPrefPath("", "melee-pc");
            if (pref != NULL) {
                snprintf(dir, sizeof dir, "%sskins", pref);
                SDL_free(pref);
            }
#endif
        }
        if (dir[0] != '\0' && !SDL_CreateDirectory(dir)) {
            pc_log_line("skins: cannot make %s: %s", dir, SDL_GetError());
        }
    }
    return dir[0] != '\0' ? dir : NULL;
}

/* --- the disc layer's file calls (any thread, each handle its own FILE) --- */

static void* skin_open(void* userdata) {
    return fopen(((const Skin*)userdata)->path, "rb");
}

static void skin_close(void* handle) {
    fclose(handle);
}

static int64_t skin_read(void* handle, uint8_t* buf, size_t len) {
    const size_t n = fread(buf, 1, len, handle);
    return n == 0 && ferror((FILE*)handle) ? -1 : (int64_t)n;
}

static int64_t skin_seek(void* handle, int64_t offset, int32_t whence) {
    if (offset < 0 || offset > INT32_MAX || fseek(handle, (long)offset, whence) != 0) { // NOLINT
        return -1;
    }
    return ftell(handle);
}

/* --- checks --- */

static uint32_t be32(const uint8_t* p) {
    return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
}

/* What HSD_ArchiveParse takes on trust: the sizes, the pointers it relocates
 * and the names. NULL when they hold, and `symbols` is then the file's. */
static const char* check_archive(const uint8_t* d, size_t size, char** symbols) {
    if (size < 0x20) {
        return "too short";
    }
    const uint64_t data = be32(d + 4), relocs = be32(d + 8), publics = be32(d + 12), externs = be32(d + 16);
    if (be32(d) != size) {
        return "not a costume file, or cut short";
    }
    const uint64_t reloc_at = 0x20 + data;
    const uint64_t public_at = reloc_at + relocs * 4;
    const uint64_t names_at = public_at + (publics + externs) * 8;
    if (names_at >= size || publics == 0 || d[size - 1] != 0) {
        return "bad header";
    }
    for (uint64_t i = 0; i < relocs; i++) {
        const uint64_t at = be32(d + reloc_at + i * 4);
        if (at + 4 > data || be32(d + 0x20 + at) >= data) {
            return "bad pointer";
        }
    }
    const size_t names_size = size - (size_t)names_at;
    size_t total = 1;
    for (int pass = 0; pass < 2; pass++) {
        char* out = NULL;
        if (pass == 1) {
            out = *symbols = calloc(total, 1);
            if (out == NULL) {
                return "out of memory";
            }
        }
        for (uint64_t i = 0; i < publics; i++) {
            const uint32_t at = be32(d + public_at + i * 8), name = be32(d + public_at + i * 8 + 4);
            if (at >= data || name >= names_size) {
                return "bad symbol";
            }
            /* The file's last byte is a NUL (above). */
            const char* s = (const char*)d + names_at + name;
            const size_t len = strlen(s) + 1;
            if (len == 1 || len > 128) {
                return "bad symbol";
            }
            if (pass == 0) {
                total += len;
            } else {
                memcpy(out, s, len);
                out += len;
            }
        }
    }
    return NULL;
}

/* The size of the costume the skin stands on, 0 when the disc has none. Red
 * Falcon's is one file per language. */
static size_t stock_size(const char* name) {
    static const char* const ext[] = {".dat", ".usd"};
    size_t size = 0;
    for (int i = 0; i < 2; i++) {
        char path[16];
        DVDFileInfo info;
        snprintf(path, sizeof path, "/%.6s%s", name, ext[i]);
        if (DVDConvertPathToEntrynum(path) >= 0 && DVDOpen(path, &info)) {
            if (info.length > size) {
                size = info.length;
            }
            DVDClose(&info);
        }
    }
    return size;
}

static const char* load_skin(Skin* skin, const char* name) {
    const size_t stock = stock_size(name);
    if (stock == 0) {
        return "no costume of that name on the disc";
    }
    size_t size = 0;
    uint8_t* data = SDL_LoadFile(skin->path, &size);
    if (data == NULL) {
        return "cannot read it";
    }
    const char* error = size > stock + SIZE_SLACK ? "too big" : check_archive(data, size, &skin->symbols);
    SDL_free(data);
    if (error != NULL) {
        free(skin->symbols);
        skin->symbols = NULL;
    } else if (size > stock && size - stock > s_most_over) {
        s_most_over = size - stock;
    }
    skin->size = size;
    return error;
}

/* "PlFxNr.dat", or with a label: "PlFxNr Shadow.dat", "PlFxNr-2.dat". A name
 * that goes straight on is another kind of file (Kirby's PlKbNrCpFx.dat). */
static bool is_skin_name(const char* name) {
    return strlen(name) >= 10 && !SDL_isalnum((unsigned char)name[6]);
}

/* "PlFxNr Shadow.dat": "Shadow". Only what the menu's font call has a
 * glyph for (HSD_SisLib_803A67EC): it takes any other byte, and the one after
 * it, for a Shift-JIS character. */
static void set_label(Skin* skin, const char* name) {
    const char* end = name + strlen(name) - 4;
    size_t n = 0;
    name += 6;
    while (name < end && (*name == ' ' || *name == '-' || *name == '_')) {
        name++;
    }
    for (; name < end && n < sizeof skin->label - 1; name++) {
        if ((*name >= 'a' && *name <= 'z') || (*name >= 'A' && *name <= 'Z') || (*name >= '0' && *name <= '9') ||
            strchr(" \"',-.:#/+?!()*@%<>=[]&_", *name) != NULL)
        {
            skin->label[n++] = *name;
        }
    }
    while (n > 0 && skin->label[n - 1] == ' ') {
        n--;
    }
    skin->label[n] = '\0';
}

/* By name, a plain "PlFxNr.dat" before the labelled ones. */
static int by_name(const void* a, const void* b) {
    const char* x = *(const char* const*)a;
    const char* y = *(const char* const*)b;
    const int slot = SDL_strncasecmp(x, y, 6);
    if (slot != 0) {
        return slot;
    }
    const bool plain_x = strlen(x) == 10, plain_y = strlen(y) == 10;
    return plain_x != plain_y ? (plain_x ? -1 : 1) : SDL_strcasecmp(x, y);
}

unsigned pc_skins_heap_extra(void) {
    return (unsigned)((s_most_over * FIGHT_COSTUMES + 0xFFFF) & ~(size_t)0xFFFF);
}

void pc_skins_register(void) {
    const char* dir = pc_skins_dir();
    if (dir == NULL || s_count != 0) {
        return;
    }
    int n = 0;
    char** names = SDL_GlobDirectory(dir, "Pl????*.dat", SDL_GLOB_CASEINSENSITIVE, &n);
    if (names == NULL) {
        pc_log_line("skins: cannot list %s: %s", dir, SDL_GetError());
        return;
    }
    qsort((void*)names, (size_t)n, sizeof names[0], by_name);
    for (int i = 0; i < n && s_count < MAX_SKINS; i++) {
        Skin* skin = &s_skins[s_count];
        if (!is_skin_name(names[i])) {
            continue;
        }
        int number = 1;
        for (int j = 0; j < s_count; j++) {
            number += SDL_strncasecmp(s_skins[j].disc_name + 4, names[i] + 2, 4) == 0;
        }
        snprintf(skin->disc_name, sizeof skin->disc_name, "/Sk%d%.4s.dat", number % 10, names[i] + 2);
        snprintf(skin->path, sizeof skin->path, "%s/%s", dir, names[i]);
        const char* error =
            number > PC_COSTUME_SKINS ? "too many over that costume" : load_skin(skin, names[i]);
        if (error != NULL) {
            pc_log_line("skins: %s left out: %s", names[i], error);
            continue;
        }
        set_label(skin, names[i]);
        s_count++;
    }
    SDL_free(names);
    pc_log_line("skins: %d in %s, extra skins %s", s_count, dir, pc_is_extra_skins_enabled() ? "on" : "off");
    if (s_count == 0) {
        return;
    }

    static const AuroraOverlayCallbacks callbacks = {skin_open, skin_close, skin_read, skin_seek};
    static AuroraOverlayFile files[MAX_SKINS];
    for (int i = 0; i < s_count; i++) {
        files[i].fileName = s_skins[i].disc_name;
        files[i].userData = &s_skins[i];
        files[i].size = s_skins[i].size;
    }
    aurora_dvd_overlay_callbacks(&callbacks);
    aurora_dvd_overlay_files(files, (size_t)s_count, NULL);
}

static bool has_symbol(const Skin* skin, const char* name) {
    for (const char* s = skin->symbols; *s != '\0'; s += strlen(s) + 1) {
        if (strcmp(s, name) == 0) {
            return true;
        }
    }
    return false;
}

const char* pc_skin_file(const char* stock_name, int number, const char* joint, const char* matanim) {
    /* "PlFxNr.dat", or "PlCaRe." where the language picks the extension. */
    if (stock_name == NULL || joint == NULL || strlen(stock_name) < 7 || stock_name[6] != '.') {
        return NULL;
    }
    for (int i = 0; i < s_count; i++) {
        const Skin* skin = &s_skins[i];
        if (skin->disc_name[3] == '0' + number && SDL_strncasecmp(skin->disc_name + 4, stock_name + 2, 4) == 0) {
            return has_symbol(skin, joint) && (matanim == NULL || has_symbol(skin, matanim)) ?
                       skin->disc_name + 1 :
                       NULL;
        }
    }
    return NULL;
}

/* --- names and portraits (the CSS) --- */

static Skin* skin_of(const char* file) {
    for (int i = 0; file != NULL && i < s_count; i++) {
        if (strcmp(s_skins[i].disc_name + 1, file) == 0) {
            return &s_skins[i];
        }
    }
    return NULL;
}

const char* pc_skin_label(const char* file) {
    const Skin* skin = skin_of(file);
    return skin != NULL && skin->label[0] != '\0' ? skin->label : NULL;
}

/* GX_TF_RGBA8: 4x4 blocks, each its 16 AR pairs, then its 16 GB pairs. The
 * edge fills a block the picture ends in. */
static uint8_t* to_rgba8_tiles(const uint8_t* rgba, int width, int height) {
    const int across = (width + 3) / 4, down = (height + 3) / 4;
    uint8_t* tiles = SDL_aligned_alloc(32, (size_t)across * (size_t)down * 64);
    if (tiles == NULL) {
        return NULL;
    }
    uint8_t* out = tiles;
    for (int by = 0; by < down; by++) {
        for (int bx = 0; bx < across; bx++, out += 64) {
            for (int i = 0; i < 16; i++) {
                const int x = SDL_min(bx * 4 + i % 4, width - 1), y = SDL_min(by * 4 + i / 4, height - 1);
                const uint8_t* p = rgba + ((size_t)y * (size_t)width + (size_t)x) * 4;
                out[i * 2] = p[3];
                out[i * 2 + 1] = p[0];
                out[32 + i * 2] = p[1];
                out[32 + i * 2 + 1] = p[2];
            }
        }
    }
    return tiles;
}

static void read_picture(Skin* skin) {
    char path[sizeof skin->path];
    size_t size = 0;
    int n = 0;
    snprintf(path, sizeof path, "%.*s.png", (int)strlen(skin->path) - 4, skin->path);
    if (!SDL_GetPathInfo(path, NULL)) {
        return; /* none */
    }
    void* data = SDL_LoadFile(path, &size);
    if (data == NULL || size > INT32_MAX) {
        pc_log_line("skins: cannot read %s", path);
        SDL_free(data);
        return;
    }
    if (!stbi_info_from_memory(data, (int)size, &skin->width, &skin->height, &n) || skin->width > PICTURE_MAX ||
        skin->height > PICTURE_MAX)
    {
        pc_log_line("skins: %s is no PNG of up to %d pixels a side", path, PICTURE_MAX);
        SDL_free(data);
        return;
    }
    uint8_t* rgba = stbi_load_from_memory(data, (int)size, &skin->width, &skin->height, &n, 4);
    SDL_free(data);
    if (rgba == NULL) {
        pc_log_line("skins: cannot decode %s: %s", path, stbi_failure_reason());
        return;
    }
    skin->picture = to_rgba8_tiles(rgba, skin->width, skin->height);
    stbi_image_free(rgba);
}

bool pc_skin_picture(const char* file, void** texels, int* width, int* height) {
    Skin* skin = skin_of(file);
    if (skin == NULL) {
        return false;
    }
    if (!skin->picture_read) {
        skin->picture_read = true;
        read_picture(skin);
    }
    *texels = skin->picture;
    *width = skin->width;
    *height = skin->height;
    return skin->picture != NULL;
}
