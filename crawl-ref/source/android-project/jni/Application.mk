# Uncomment this if you're using STL in your project
# See CPLUSPLUS-SUPPORT.html in the NDK documentation for more information
APP_STL := c++_shared

APP_ABI := all

# Windows: pass long object lists via response files, or linking libmain.so
# exceeds the 32K command-line limit (make error 87).
APP_SHORT_COMMANDS := true

# Touch UI: always compile optimised (-O2). Gradle builds the debug APK we
# install with NDK_DEBUG=1, which otherwise means -O0: a slow game that uses
# more battery.
APP_OPTIM := release

APP_CFLAGS := -fexceptions
APP_CXXFLAGS := -frtti -std=c++11 $(APP_CFLAGS)
