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

#define MAX_SKINS 192
/* How much bigger than its stock costume a skin may be. The heap costumes load
 * into grows by the most that takes (pc_skins_heap_extra). */
#define SIZE_SLACK (1024 * 1024)
/* The costumes a fight loads: four players, each up to two fighters. */
#define FIGHT_COSTUMES 8

typedef struct Skin {
    char disc_name[16]; /* "/Sk1FxNr.dat": the first over PlFxNr.dat */
    char path[640];
    size_t size;
    char* symbols; /* the public ones, each NUL-terminated, then an empty one */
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
