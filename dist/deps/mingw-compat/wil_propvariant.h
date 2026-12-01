// MinGW/GCC compatibility shim for wil.
// wil/resource.h only defines wil::unique_prop_variant when _MSC_EXTENSIONS is set
// (it is an MSVC-only macro), so add the same alias manually.
#pragma once
#include <windows.h>
#include <propidl.h>
#include <wil/resource.h>

#if !defined(_MSC_EXTENSIONS)
namespace wil {
using unique_prop_variant = wil::unique_struct<
    PROPVARIANT,
    decltype(&::PropVariantClear), ::PropVariantClear,
    decltype(&::PropVariantInit), ::PropVariantInit>;
}
#endif
