/**
 * @file
 * @brief Collection of startup related functions and objects
**/

#pragma once

bool startup_step();

#ifdef __ANDROID__
// Touch UI (09 S22): the goodbye screen's choice, used by the next
// startup_step().
enum class touch_after_game
{
    none,       // normal behaviour
    main_menu,  // "Back to main menu": always show the main menu
    play_again, // "Play again": same species + background, no menu
};
void touch_set_after_game(touch_after_game choice);
#endif
void cio_init();
