@echo off
setlocal
rem Build as-cmd (server-core CMD server) with MSYS2 UCRT64 GCC 16.
rem One-time deps:
rem   pacman -S --needed mingw-w64-ucrt-x86_64-cmake mingw-w64-ucrt-x86_64-ninja ^
rem     mingw-w64-ucrt-x86_64-protobuf mingw-w64-ucrt-x86_64-asio ^
rem     mingw-w64-ucrt-x86_64-spdlog mingw-w64-ucrt-x86_64-cxxopts
set "ROOT=%~dp0"
set "ROOT=%ROOT:~0,-1%"
set "ROOTF=%ROOT:\=/%"
set "MSYS=D:\Compiler\MSYS2"
set "COMPAT=%ROOTF%/dist/deps/mingw-compat"
set "DEPS=%ROOTF%/dist/deps/cmake-deps"
set "BUILD=%ROOTF%/server-core/out/build/win-ucrt"
set "PATH=%MSYS%\ucrt64\bin;%PATH%"

cmake -S "%ROOTF%/server-core" -B "%BUILD%" -G Ninja ^
  -DCMAKE_BUILD_TYPE=Release ^
  -Dprotobuf_MODULE_COMPATIBLE=ON ^
  -DCMAKE_C_COMPILER=gcc ^
  -DCMAKE_CXX_COMPILER=g++ ^
  -Dasio_DIR=%DEPS% ^
  -Dcxxopts_DIR=%DEPS% ^
  -DCMAKE_CXX_FLAGS="-D_WINDOWS -I%COMPAT% -include %COMPAT%/ks_guids.h" ^
  -DCMAKE_CXX_STANDARD_LIBRARIES="-lws2_32 -lole32 -loleaut32 -luuid -lpropsys -liphlpapi -lmswsock" ^
  -DCMAKE_INSTALL_PREFIX=%ROOTF%/server-core/out/install/win-ucrt
if errorlevel 1 goto :fail

cmake --build "%BUILD%" -j 8
if errorlevel 1 goto :fail

if not exist "%ROOT%\dist\bin" mkdir "%ROOT%\dist\bin"
copy /y "%ROOT%\server-core\out\build\win-ucrt\as-cmd.exe" "%ROOT%\dist\bin\as-cmd.exe" >nul
if errorlevel 1 goto :fail
echo.
echo Build OK: %ROOT%\dist\bin\as-cmd.exe
exit /b 0

:fail
echo Build FAILED
exit /b 1