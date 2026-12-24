/* SPDX-License-Identifier: GPL-3.0-or-later */
/* Extra skins: the player's own costume files, as extra choices next to every
 * fighter's own costumes on the character select screen.
 *
 * A skin is a costume archive in the skins folder (pc_skins_dir), named after
 * the stock costume it stands on (PlFxNr.dat: Fox's normal one), with any
 * label behind it: "PlFxNr Shadow.dat". It never replaces that costume, and
 * up to PC_COSTUME_SKINS stand on one, in the order of their names. Wherever
 * the game carries a player's costume (the CSS, the preload cache, the
 * player, the results), skin s (from 0) over costume n is
 * PC_EXTRA_COSTUME * (s + 1) + n.
 * Only the fighter's model comes from the skin; portraits, stock icons,
 * Kirby's hats and every table by costume go by pc_costume_base. Offline
 * only: a peer has no such file. */
#ifndef PC_SKINS_H
#define PC_SKINS_H

#include <stdbool.h>

/* No fighter has more than 6 costumes, and 0xFF (every costume) isn't one.
 * The results screen keeps a costume in 6 bits, so they end at 64. */
#define PC_EXTRA_COSTUME 8
#define PC_COSTUME_SKINS 7
#define PC_EXTRA_COSTUMES (PC_EXTRA_COSTUME * PC_COSTUME_SKINS)

static inline bool pc_costume_is_extra(int costume) {
    return costume >= PC_EXTRA_COSTUME && costume < PC_EXTRA_COSTUME + PC_EXTRA_COSTUMES;
}
static inline int pc_costume_base(int costume) {
    return pc_costume_is_extra(costume) ? costume % PC_EXTRA_COSTUME : costume;
}
/* Which of its costume's skins an extra one is, from 1. */
static inline int pc_costume_skin(int costume) {
    return costume / PC_EXTRA_COSTUME;
}

#ifdef __cplusplus
extern "C" {
#endif

/* The skins folder, made if it's missing: on Android the app has to make it,
 * as it can't read one that adb made. NULL when there is none. */
const char* pc_skins_dir(void);
/* Checks the folder's files and adds the good ones to the disc's. Once, with
 * the disc open and before the game starts. */
void pc_skins_register(void);
/* The disc name of skin number `skin` (from 1) over `stock_name`, or NULL:
 * none, or it lacks the symbols (`matanim` may be NULL). */
const char* pc_skin_file(const char* stock_name, int skin, const char* joint, const char* matanim);
/* The room the skins may need in the heap costumes load into, on top of what
 * the game's own need. */
unsigned pc_skins_heap_extra(void);
/* The menu's Extra skins switch: whether the CSS offers them. */
bool pc_is_extra_skins_enabled(void);

/* src/melee/ft/ftdata.c: whether character `ckind` has the extra costume
 * `costume`, for either of its fighters (Zelda or Sheik, Popo or Nana). */
bool ftData_HasExtraCostume(int ckind, int costume);

#ifdef __cplusplus
}
#endif

#endif
