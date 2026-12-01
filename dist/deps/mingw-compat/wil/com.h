// Minimal WIL shim for MinGW-w64 (GCC). Upstream WIL only builds with MSVC,
// so map the handful of types/functions this project uses onto WRL / raw Win32.
#pragma once
#ifndef WIL_MINGW_COMPAT_COM_H
#define WIL_MINGW_COMPAT_COM_H

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif

#include <windows.h>
#include <objbase.h>
#include <propidl.h>
#include <propvarutil.h>
#include <wrl/client.h>

#include <memory>
#include <new>
#include <type_traits>
#include <utility>

namespace wil {

template <class T>
class com_ptr : public Microsoft::WRL::ComPtr<T> {
public:
    using Microsoft::WRL::ComPtr<T>::ComPtr;

    T* get() const noexcept { return this->Get(); }
    T** put() noexcept
    {
        this->ReleaseAndGetAddressOf();
        return this->GetAddressOf();
    }
    void reset() noexcept { this->Reset(); }
};

template <class T>
class unique_cotaskmem_ptr {
public:
    using element_type = T;

    unique_cotaskmem_ptr() noexcept = default;
    explicit unique_cotaskmem_ptr(T* p) noexcept : p_(p) {}
    unique_cotaskmem_ptr(unique_cotaskmem_ptr&& o) noexcept : p_(o.p_) { o.p_ = nullptr; }
    unique_cotaskmem_ptr& operator=(unique_cotaskmem_ptr&& o) noexcept
    {
        if (this != &o) {
            reset(o.p_);
            o.p_ = nullptr;
        }
        return *this;
    }
    unique_cotaskmem_ptr(const unique_cotaskmem_ptr&) = delete;
    unique_cotaskmem_ptr& operator=(const unique_cotaskmem_ptr&) = delete;
    ~unique_cotaskmem_ptr() { reset(); }

    void reset(T* p = nullptr) noexcept
    {
        if (p_) {
            ::CoTaskMemFree(p_);
        }
        p_ = p;
    }
    T* get() const noexcept { return p_; }
    T* release() noexcept
    {
        T* t = p_;
        p_ = nullptr;
        return t;
    }
    T** put() noexcept
    {
        reset();
        return &p_;
    }
    operator T*() const noexcept { return p_; }
    T* operator->() const noexcept { return p_; }

private:
    T* p_ {};
};

template <class T, class... Args>
unique_cotaskmem_ptr<T> make_unique_cotaskmem(Args&&... args)
{
    auto* p = static_cast<T*>(::CoTaskMemAlloc(sizeof(T)));
    if (p) {
        new (p) T(std::forward<Args>(args)...);
    }
    return unique_cotaskmem_ptr<T>(p);
}

template <class Ptr>
struct out_param_t {
    Ptr& p;
    using element_type = typename Ptr::element_type;
    operator element_type**() const noexcept { return p.put(); }
};

template <class Ptr>
out_param_t<Ptr> out_param(Ptr& p)
{
    return out_param_t<Ptr> { p };
}

struct unique_prop_variant : PROPVARIANT {
    unique_prop_variant() noexcept { ::PropVariantInit(this); }
    ~unique_prop_variant() { ::PropVariantClear(this); }
    unique_prop_variant(const unique_prop_variant&) = delete;
    unique_prop_variant& operator=(const unique_prop_variant&) = delete;
};

template <class C, class I>
com_ptr<I> CoCreateInstance(DWORD clsctx = CLSCTX_ALL)
{
    com_ptr<I> result;
    ::CoCreateInstance(__uuidof(C), nullptr, clsctx, __uuidof(I), reinterpret_cast<void**>(result.GetAddressOf()));
    return result;
}

} // namespace wil

#endif // WIL_MINGW_COMPAT_COM_H