/* SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef PC_PADS_H
#define PC_PADS_H

/* The Switch 2's wireless GameCube controller, which neither Android nor SDL
 * knows: the app connects it itself (platforms/android, package
 * dev.melee.pad), and here it is an SDL gamepad like any other. Elsewhere
 * than on Android these do nothing. */

#include <stdbool.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The same numbers as in PadWire.java. */
enum {
    PC_PADS_IDLE,
    PC_PADS_SEARCHING,
    PC_PADS_CONNECTING,
    PC_PADS_CONNECTED,
    PC_PADS_PROBLEM,
};

/* On the thread that calls aurora_update(), right before it. */
void pc_pads_pump(void);

/* The start screen's button: search for a controller, or stop searching. */
void pc_pads_press(void);
/* What the start screen says: one of the numbers above, a line of text, and
 * the battery in % (-1: not known, or no controller). */
int pc_pads_status(char* text, size_t size, int* battery);

#ifdef __cplusplus
}
#endif

#endif
