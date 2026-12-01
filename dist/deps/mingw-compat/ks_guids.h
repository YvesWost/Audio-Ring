// MinGW-w64 does not ship the ksmedia GUIDs in an import library, so define
// the two WAVEFORMATEXTENSIBLE sub-formats the server uses.
#pragma once
#ifndef MIN_GUIDS_H
#define MIN_GUIDS_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef INITGUID
#define INITGUID
#endif

#include <guiddef.h>

DEFINE_GUID(KSDATAFORMAT_SUBTYPE_PCM,
    0x00000001, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);
DEFINE_GUID(KSDATAFORMAT_SUBTYPE_IEEE_FLOAT,
    0x00000003, 0x0000, 0x0010, 0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71);

#endif
