/**
 * @file
 * @brief Wrappers for sys/libc calls, mostly for charset purposes.
**/

#pragma once

#include <sys/types.h>

#include "config.h"

bool lock_file(int fd, bool write, bool wait = false);
bool unlock_file(int fd);

bool read_urandom(char *buf, int len);

#ifdef TARGET_OS_WINDOWS
# ifndef UNIX
void alarm(unsigned int seconds);
#  ifndef CRAWL_HAVE_MKSTEMP
int mkstemp(char *dummy);
#  endif
# endif
#endif

#ifdef __ANDROID__
int jni_ref_display_size();
bool jni_keyboard_control(int toggle);
void jni_more_prompt(bool waiting, bool forced);

// Touch UI: button choice popup (touch-mapping/03-prompts.txt part D, 1).
// Each button sends its text to the game as if typed; "\x1b" sends Esc and
// "\r" sends Enter. cancel_label empty = no Cancel button. The back gesture
// sends cancel_send (empty = back does nothing). docked = no dimming, buttons in a strip at the
// bottom of the screen so the game screen stays visible. The popup stays
// until jni_choice_popup_hide().
#include <string>
#include <vector>
void jni_choice_popup_show(const std::string &title,
                           const std::vector<std::string> &labels,
                           const std::vector<std::string> &sends,
                           const std::string &cancel_label = "",
                           const std::string &cancel_send = "",
                           bool docked = false);
void jni_choice_popup_hide();

// Touch UI (01-design-decisions section 17): the "Menu size" setting.
// jni_menu_row_px: minimum menu row height in DEVICE pixels (56 dp scaled
// by the setting). jni_menu_size_percent: the setting itself (100 = normal).
int jni_menu_row_px();
int jni_menu_size_percent();

// Shows the popup while in scope, hides it however the scope is left.
struct touch_choice_popup
{
    touch_choice_popup(const std::string &title,
                       const std::vector<std::string> &labels,
                       const std::vector<std::string> &sends,
                       const std::string &cancel_label = "",
                       const std::string &cancel_send = "",
                       bool docked = false)
    {
        jni_choice_popup_show(title, labels, sends, cancel_label, cancel_send,
                              docked);
    }
    ~touch_choice_popup() { jni_choice_popup_hide(); }
    touch_choice_popup(const touch_choice_popup&) = delete;
    touch_choice_popup &operator=(const touch_choice_popup&) = delete;
};
#endif

#ifndef CRAWL_HAVE_FDATASYNC
int fdatasync(int fd);
#endif

#ifndef CRAWL_HAVE_USLEEP
void usleep(unsigned long time);
#endif

int rename_u(const char *oldpath, const char *newpath);
int unlink_u(const char *pathname);
FILE *fopen_u(const char *path, const char *mode);
int mkdir_u(const char *pathname, mode_t mode);
int open_u(const char *pathname, int flags, mode_t mode);
