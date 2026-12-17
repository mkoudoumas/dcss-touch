/**
 * @file
 * @brief Skill menu.
**/

// this precompiled header must be the first include otherwise
// includes before it will be ignored without any warning in MSVC
#include "AppHdr.h"

#include <cmath>
#include <clocale>

#include "skill-menu.h"

#include "artefact.h"
#include "art-enum.h"
#include "cio.h"
#include "clua.h"
#include "command.h"
#include "describe.h"
#include "english.h" // apostrophise
#include "evoke.h"
#include "god-passive.h" // passive_t::bondage_skill_boost
#include "hints.h"
#include "options.h"
#include "output.h"
#include "religion.h"
#include "state.h"
#include "stringutil.h"
#include "tilefont.h"
#ifdef USE_TILE
 #include "tilepick.h"
 #include "tilereg-crt.h"
#endif
#include "ui.h"
#include "unwind.h"
#ifdef __ANDROID__
#include "jobs.h"
#include "outer-menu.h"
#include "syscalls.h"
#include "tilebuf.h"
#include "tilepick.h"
#include "tilesdl.h" // display_density (touch row height)
#endif

using namespace ui;

#ifdef __ANDROID__
static void _touch_skill_bar();
// a skill was long-pressed: describe it (see UISkillMenu::on_event)
static skill_type _touch_describe_pending = SK_NONE;
#endif

menu_letter2 SkillMenuEntry::m_letter;
SkillMenu skm;

static string _format_skill_target(int target);

#ifdef USE_TILE_LOCAL
bool SkillTextTileItem::handle_mouse(const wm_mouse_event& me)
{
    if (me.event == wm_mouse_event::PRESS
        && (me.button == wm_mouse_event::LEFT && me.mod & TILES_MOD_SHIFT))
    {
        skill_type sk = skill_type(get_id());
        if (is_invalid_skill(sk))
            return false;

        skm.select(sk, 'A');
        return true;
    }
    else if (me.event == wm_mouse_event::PRESS
        && me.button == wm_mouse_event::RIGHT)
    {
        skill_type sk = skill_type(get_id());
        if (is_invalid_skill(sk))
            return false;
#ifdef __ANDROID__
        // Touch UI: shown by UISkillMenu::on_event once this row's code
        // is done: the description's button bar resizes the screen, which
        // rebuilds the rows (this one included)
        _touch_describe_pending = sk;
#else
        describe_skill(sk);
#endif
        return true;
    }
    else
        return false;
}
#endif

#define NAME_SIZE 20
#define LEVEL_SIZE 5
#define PROGRESS_SIZE 6
#define APTITUDE_SIZE 5
SkillMenuEntry::SkillMenuEntry(coord_def coord)
{
#ifdef USE_TILE_LOCAL
    m_name = new SkillTextTileItem();
#else
    m_name = new TextItem();
#endif

    m_level = new NoSelectTextItem();
    m_progress = new EditableTextItem();
    m_progress->set_editable(false);
    m_aptitude = new FormattedTextItem();
    m_aptitude->allow_highlight(false);

#ifdef USE_TILE_LOCAL
    const int height = skm.get_line_height();
    m_name->set_height(height);
    if (is_set(SKMF_SKILL_ICONS))
    {
        m_level->set_height(height);
        m_progress->set_height(height);
        m_aptitude->set_height(height);
    }
#endif

#ifdef __ANDROID__
    // tall touch rows make the icon wider: give the name more room
    skm.add_item(m_name, NAME_SIZE + (is_set(SKMF_SKILL_ICONS) ? 8 : 0), coord);
#else
    skm.add_item(m_name, NAME_SIZE + (is_set(SKMF_SKILL_ICONS) ? 4 : 0), coord);
#endif
    m_name->set_highlight_colour(RED);
    skm.add_item(m_level, LEVEL_SIZE, coord);
    skm.add_item(m_progress, PROGRESS_SIZE, coord);
    skm.add_item(m_aptitude, APTITUDE_SIZE, coord);
}

// Public methods
int SkillMenuEntry::get_id()
{
    return m_name->get_id();
}

TextItem* SkillMenuEntry::get_name_item() const
{
    return m_name;
}

skill_type SkillMenuEntry::get_skill() const
{
    return m_sk;
}

static skill_set _shown_skills(skill_menu_state state)
{
    skill_set shown;
    switch (state)
    {
    case SKM_SHOW_DEFAULT:
        shown = default_shown_skills();
        break;
    case SKM_SHOW_ALL:
        for (skill_type sk = SK_FIRST_SKILL; sk < NUM_SKILLS; ++sk)
            if (!is_useless_skill(sk, false))
                shown.insert(sk);
        break;
    default:
        break;
    }
    return shown;
}

bool SkillMenuEntry::is_selectable(bool)
{
    if (is_invalid_skill(m_sk))
        return false;

    if (is_useless_skill(m_sk))
        return false;

    if (is_set(SKMF_HELP))
        return true;

    if (you.has_mutation(MUT_DISTRIBUTED_TRAINING))
        return false;

    if (mastered())
        return false;

    // if it's visible at this point, it's selectable.
    return true;
}

bool SkillMenuEntry::is_set(int flag) const
{
    return skm.is_set(flag);
}

bool SkillMenuEntry::mastered() const
{
    return (is_set(SKMF_EXPERIENCE) ? skm.get_raw_skill_level(m_sk)
                                    : you.skills[m_sk]) >= MAX_SKILL_LEVEL;
}

void SkillMenuEntry::refresh(bool keep_hotkey)
{
    if (m_sk == SK_TITLE)
        set_title();
    else if (is_invalid_skill(m_sk) || is_useless_skill(m_sk, false))
        _clear();
    else
    {
        set_name(keep_hotkey);
        set_display();
        if (is_set(SKMF_APTITUDE))
            set_aptitude();
    }
}

void SkillMenuEntry::set_display()
{
    if (m_sk == SK_TITLE)
        set_title();

    if (is_invalid_skill(m_sk))
        return;

    switch (skm.get_state(SKM_VIEW))
    {
    case SKM_VIEW_TRAINING:  set_training();         break;
    case SKM_VIEW_COST:      set_cost();             break;
    case SKM_VIEW_TARGETS:   set_targets();          break;
    case SKM_VIEW_PROGRESS:  set_progress();         break;
    case SKM_VIEW_NEW_LEVEL: set_new_level();        break;
    case SKM_VIEW_POINTS:    set_points();           break;
    default: die("Invalid view state.");
    }
}

void SkillMenuEntry::set_name(bool keep_hotkey)
{
    if (is_invalid_skill(m_sk))
        return;

    if (!keep_hotkey)
        m_name->clear_hotkeys();

    if (is_selectable(keep_hotkey))
    {
        if (!keep_hotkey)
        {
            m_name->add_hotkey(++m_letter);
            m_name->add_hotkey(toupper_safe(m_letter));
        }
        m_name->set_id(m_sk);
        m_name->allow_highlight(true);
    }
    else
    {
        m_name->set_id(-1);
        m_name->allow_highlight(false);
    }

    m_name->set_text(make_stringf("%s %-15s", get_prefix().c_str(),
                                skill_name(m_sk)));
    m_name->set_fg_colour(get_colour());
#ifdef USE_TILE_LOCAL
    if (is_set(SKMF_SKILL_ICONS))
    {
        m_name->clear_tile();
        if (you.skills[m_sk] >= MAX_SKILL_LEVEL)
            m_name->add_tile(tile_def(tileidx_skill(m_sk, TRAINING_MASTERED)));
        else if (you.training[m_sk] == TRAINING_DISABLED)
            m_name->add_tile(tile_def(tileidx_skill(m_sk, TRAINING_INACTIVE)));
        else
            m_name->add_tile(tile_def(tileidx_skill(m_sk, you.train[m_sk])));
    }
#endif
    set_level();
}

void SkillMenuEntry::set_skill(skill_type sk)
{
    m_sk = sk;
    refresh(false);
}

// Private Methods
void SkillMenuEntry::_clear()
{
    m_sk = SK_NONE;

    m_name->set_text("");
    m_level->set_text("");
    m_progress->set_text("");
    m_aptitude->set_text("");

    m_name->set_id(-1);
    m_name->clear_hotkeys();
    m_name->allow_highlight(false);
#ifdef USE_TILE_LOCAL
    if (is_set(SKMF_SKILL_ICONS))
        m_name->clear_tile();
#endif
}
COLOURS SkillMenuEntry::get_colour() const
{
    // Skills being actively trained may get further distinction.
    bool use_bright_colour = you.train[m_sk] == TRAINING_ENABLED
        || you.train[m_sk] == TRAINING_FOCUSED;

    if (is_set(SKMF_HELP))
        return LIGHTGRAY;
    else if (skm.get_state(SKM_LEVEL) == SKM_LEVEL_ENHANCED
             && you.skill(m_sk, 10, true) != you.skill(m_sk, 10, false))
    {
        if (you.skill(m_sk, 10, true) < you.skill(m_sk, 10, false))
            return use_bright_colour ? LIGHTGREEN : GREEN;
        else
            return use_bright_colour ? LIGHTMAGENTA : MAGENTA;
    }
    else if (mastered())
        return YELLOW;
    else if (!you.training[m_sk])
        return DARKGREY;
    else if (you.skill_manual_points[m_sk])
        return LIGHTBLUE;
    else if (you.train[m_sk] == TRAINING_FOCUSED)
        return WHITE;
    else
        return LIGHTGREY;
}

string SkillMenuEntry::get_prefix()
{
    int letter;
    const vector<int> hotkeys = m_name->get_hotkeys();

    if (!hotkeys.empty())
        letter = hotkeys[0];
    else
        letter = ' ';

    const int sign = (is_useless_skill(m_sk) || mastered()) ? ' ' :
                                   (you.train[m_sk] == TRAINING_FOCUSED) ? '*' :
                                          you.train[m_sk] ? '+'
                                                          : '-';
    return make_stringf(" %c %c", letter, sign);
}

void SkillMenuEntry::set_aptitude()
{
    string text = "<white>";

    const bool manual = you.skill_manual_points[m_sk] > 0;
    const int apt = species_apt(m_sk, you.species);

    if (apt != 0)
        text += make_stringf("%+d", apt);
    else
        text += make_stringf(" %d", apt);

    text += "</white>";
    if (apt < 10 && apt > -10)
        text += " ";

    if (manual)
    {
        skm.set_flag(SKMF_MANUAL);
        text += "<lightred>+4</lightred>";
    }

    m_aptitude->set_text(text);
}

void SkillMenuEntry::set_level()
{
    int level;
    const bool real = skm.get_state(SKM_LEVEL) != SKM_LEVEL_ENHANCED;

    if (is_set(SKMF_EXPERIENCE))
        level = skm.get_saved_skill_level(m_sk, real);
    else
        level = you.skill(m_sk, 10, real);

    if (mastered())
        m_level->set_text(to_string(level / 10));
    else
        m_level->set_text(make_stringf("%4.1f", level / 10.0));
    m_level->set_fg_colour(get_colour());
}

void SkillMenuEntry::set_new_level()
{
    m_progress->set_editable(false);

    const bool real = skm.get_state(SKM_LEVEL) != SKM_LEVEL_ENHANCED;
    int new_level = 0;
    if (is_set(SKMF_EXPERIENCE) && is_selectable())
    {
        new_level = you.skill(m_sk, 10, real);
        m_progress->set_fg_colour(CYAN);
        if (you.training[m_sk])
            m_progress->set_text(make_stringf("> %4.1f", new_level / 10.0));
        else
            m_progress->set_text(string(PROGRESS_SIZE, ' '));
        return;
    }

    if (is_selectable())
        m_progress->set_text(make_stringf("> %4.1f", new_level / 10.0));
    else
        m_progress->set_text("");

}

void SkillMenuEntry::set_points()
{
    m_progress->set_text(make_stringf("%5d", you.skill_points[m_sk]));
    m_progress->set_fg_colour(LIGHTGREY);
    m_progress->set_editable(false);
}

void SkillMenuEntry::set_progress()
{
    if (mastered())
        m_progress->set_text("");
    else
    {
        m_progress->set_text(make_stringf(" %2d%%",
                                          get_skill_percentage(m_sk)));
    }
    m_progress->set_fg_colour(CYAN);
    m_progress->set_editable(false);
}

EditableTextItem *SkillMenuEntry::get_progress()
{
    return m_progress;
}

// Whether to display the base target or the modified one.
static bool _shown_target_is_base(skill_type sk)
{
    const bool base = skm.get_state(SKM_LEVEL) == SKM_LEVEL_NORMAL;
    // If the skill isn't actually modified, show whatever target exists.
    if (!you.get_training_target(sk, base)
        && you.get_training_target(sk, !base)
        && you.skill(sk, 10, true, false) == you.skill(sk, 10, false, false))
    {
        return !base;
    }
    return base;
}

void SkillMenuEntry::set_targets()
{
    const bool base = _shown_target_is_base(m_sk);
    int target = you.get_training_target(m_sk, base);
    if (target == 0)
    {
        m_progress->set_text("--");
        m_progress->set_fg_colour(DARKGREY);
    }
    else
    {
        m_progress->set_text(_format_skill_target(target));
        if (target_met(m_sk, base))
            m_progress->set_fg_colour(DARKGREY); // mainly comes up in wizmode
        else
            m_progress->set_fg_colour(get_colour());
    }
    m_progress->set_editable(true, 4);
}

void SkillMenuEntry::set_title()
{
    m_name->allow_highlight(false);
    m_name->set_text("     Skill");
    m_level->set_text("Level");

    m_name->set_fg_colour(BLUE);
    m_level->set_fg_colour(BLUE);
    m_progress->set_fg_colour(BLUE);

    if (is_set(SKMF_APTITUDE))
        m_aptitude->set_text("<blue>Apt </blue>");

    switch (skm.get_state(SKM_VIEW))
    {
    case SKM_VIEW_TRAINING:  m_progress->set_text("Train"); break;
    case SKM_VIEW_TARGETS:   m_progress->set_text("Target"); break;
    case SKM_VIEW_PROGRESS:  m_progress->set_text("Progr"); break;
    case SKM_VIEW_POINTS:    m_progress->set_text("Points");break;
    case SKM_VIEW_COST:      m_progress->set_text("Cost");  break;
    case SKM_VIEW_NEW_LEVEL: m_progress->set_text("> New"); break;
    default: die("Invalid view state.");
    }
}

void SkillMenuEntry::set_training()
{
    m_progress->set_editable(false);

    if (!you.training[m_sk])
        m_progress->set_text("");
    else
        m_progress->set_text(make_stringf("%2d%%", you.training[m_sk]));
    m_progress->set_fg_colour(BROWN);
}

void SkillMenuEntry::set_cost()
{
    m_progress->set_editable(false);

    if (you.skills[m_sk] == MAX_SKILL_LEVEL)
        return;
    if (you.skill_manual_points[m_sk])
        m_progress->set_fg_colour(LIGHTRED);
    else
        m_progress->set_fg_colour(CYAN);

    auto ratio = scaled_skill_cost(m_sk);
    // Don't let the displayed number go greater than 4 characters
    if (ratio > 0)
        m_progress->set_text(make_stringf("%4.*f", ratio < 100 ? 1 : 0, ratio));
}

SkillMenuSwitch::SkillMenuSwitch(string name, int hotkey) : m_name(name)
{
    add_hotkey(hotkey);
    set_highlight_colour(YELLOW);
}

void SkillMenuSwitch::add(skill_menu_state state)
{
    m_states.push_back(state);
    if (m_states.size() == 1)
        m_state = state;
}
skill_menu_state SkillMenuSwitch::get_state()
{
    return m_state;
}

static bool _any_crosstrained()
{
    for (skill_type sk = SK_FIRST_SKILL; sk < NUM_SKILLS; ++sk)
    {
        // Assumes crosstraining is symmetric; otherwise we should
        // iterate over the result of get_crosstrain_skills and
        // check the levels of *those* skills
        if (you.skill_points[sk]
            && !get_crosstrain_skills(sk).empty())
        {
            // Didn't necessarily boost us by a noticeable amount,
            // but close enough.
            return true;
        }
    }
    return false;
}

static bool _charlatan_bonus()
{
    if (you.unrand_equipped(UNRAND_CHARLATANS_ORB)
        && you.skill(SK_EVOCATIONS, 10, true) > 0)
    {
        return true;
    }
    return false;
}

static bool _hermit_bonus()
{
    if (you.unrand_equipped(UNRAND_HERMITS_PENDANT)
        && you.skill(SK_INVOCATIONS, 10,  true) < 140)
    {
        return true;
    }
    return false;
}

static bool _hermit_penalty()
{
    if (you.unrand_equipped(UNRAND_HERMITS_PENDANT))
    {
        if (you.skill(SK_EVOCATIONS, 10, true) > 0
            || you.skill(SK_INVOCATIONS, 10, true) > 140)
        return true;
    }
    return false;
}

static bool _wildshape_bonus()
{
    if (you.skill(SK_SHAPESHIFTING, 10, true) > 0
        && you.wearing_jewellery(AMU_WILDSHAPE))
    {
        return true;
    }
    return false;
}

string SkillMenuSwitch::get_help()
{
    switch (m_state)
    {
    case SKM_MODE_AUTO:
        return "In automatic mode, skills are trained as you use them.";
    case SKM_MODE_MANUAL:
        return "In manual mode, experience is spread evenly across all "
                "activated skills.";
    case SKM_DO_PRACTISE:
        if (skm.is_set(SKMF_SIMPLE))
            return hints_skills_info();
        else
            return "Press the letter of a skill to choose whether you want to "
                   "practise it. Skills marked with '<darkgrey>-</darkgrey>' "
                   "will not be trained.";
    case SKM_DO_FOCUS:
        return "Press the letter of a skill to cycle between "
               "<darkgrey>disabled</darkgrey> (<darkgrey>-</darkgrey>), "
               "enabled (+) and <white>focused</white> (<white>*</white>). "
               "Focused skills train twice as fast relative to others.";
    case SKM_LEVEL_ENHANCED:
    {
        string result;
        if (skm.is_set(SKMF_ENHANCED))
        {
            vector<string> causes;
            if (you.duration[DUR_HEROISM])
                causes.push_back("Heroism");

            if (!you.skill_boost.empty()
                && have_passive(passive_t::bondage_skill_boost))
            {
                causes.push_back(apostrophise(god_name(you.religion))
                                 + " power");
            }
            if (_any_crosstrained())
                causes.push_back("cross-training");
            if (_hermit_bonus())
                causes.push_back("the Hermit's pendant");
            if (_wildshape_bonus())
                causes.push_back("wildshape");
            if (_charlatan_bonus())
                causes.push_back("the Charlatan's Orb");
            if (you.form == transformation::walking_scroll)
                causes.push_back("scribal knowledge");
            if (you.form == transformation::jademantle)
                causes.push_back("jademantle form");
            result = "Skills enhanced by "
                     + comma_separated_line(causes.begin(), causes.end())
                     + " are in <green>green</green>.";
        }

        if (skm.is_set(SKMF_REDUCED))
        {
            vector<const char *> causes;
            if (player_under_penance(GOD_ASHENZARI))
                causes.push_back("Ashenzari's anger");
            if (_hermit_penalty())
                causes.push_back("the Hermit's pendant");
            if (you.has_bane(BANE_DILETTANTE))
                causes.push_back("the Bane of the Dilettante");
            if (you.form == transformation::jademantle)
                causes.push_back("jademantle form");
            if (!result.empty())
                result += " ";
            result += "Skills reduced by "
                      + comma_separated_line(causes.begin(), causes.end())
                      + " are in <magenta>magenta</magenta>.";
        }

        if (!result.empty())
            return result;
    }
    case SKM_VIEW_TRAINING:
        if (skm.is_set(SKMF_SIMPLE))
            return hints_skill_training_info();
        else
            return "The percentage of incoming experience used"
                   " to train each skill is in <brown>brown</brown>.\n";
    case SKM_VIEW_TARGETS:
        if (skm.is_set(SKMF_SIMPLE))
            return hints_skill_targets_info();
        else
            return "The current training targets, if any.\n";
    case SKM_VIEW_PROGRESS:
        return "The percentage of the progress done before reaching next "
               "level is in <cyan>cyan</cyan>.\n";
    case SKM_VIEW_COST:
    {
        if (skm.is_set(SKMF_SIMPLE))
            return hints_skill_costs_info();

        string result =
               "The relative cost of raising each skill is in "
               "<cyan>cyan</cyan>";
        if (skm.is_set(SKMF_MANUAL))
        {
            result += " (or <lightred>red</lightred> if enhanced by a "
                      "manual)";
        }
        result += ".\n";
        return result;
    }
    default: return "";
    }
}

string SkillMenuSwitch::get_name(skill_menu_state state)
{
    switch (state)
    {
    case SKM_MODE_AUTO:      return "auto";
    case SKM_MODE_MANUAL:    return "manual";
    case SKM_DO_PRACTISE:    return "train";
    case SKM_DO_FOCUS:       return "focus";
    case SKM_SHOW_DEFAULT:   return "useful";
    case SKM_SHOW_ALL:       return "all";
    case SKM_LEVEL_ENHANCED:
        return (skm.is_set(SKMF_ENHANCED)
                && skm.is_set(SKMF_REDUCED)) ? "modified" :
                   skm.is_set(SKMF_ENHANCED) ? "enhanced"
                                             : "reduced";
    case SKM_LEVEL_NORMAL:   return "base";
    case SKM_VIEW_TRAINING:  return "training";
    case SKM_VIEW_TARGETS:   return "targets";
    case SKM_VIEW_PROGRESS:  return "progress";
    case SKM_VIEW_POINTS:    return "points";
    case SKM_VIEW_NEW_LEVEL: return "new level";
    case SKM_VIEW_COST:      return "cost";
    default: die ("Invalid switch state.");
    }
}

void SkillMenuSwitch::set_state(skill_menu_state state)
{
    // We only set it if it's a valid state.
    for (auto candidate : m_states)
    {
        if (candidate == state)
        {
            m_state = state;
            return;
        }
    }
}

int SkillMenuSwitch::size() const
{
    if (m_states.size() <= 1)
        return 0;
    else
        return formatted_string::parse_string(m_text).width();
}

bool SkillMenuSwitch::toggle()
{
    if (m_states.size() <= 1)
        return false;

    auto it = find(begin(m_states), end(m_states), m_state);
    ASSERT(it != m_states.end());
    ++it;
    if (it == m_states.end())
        it = m_states.begin();

    m_state = *it;
    update();
    return true;
}

void SkillMenuSwitch::update()
{
    if (m_states.size() <= 1)
    {
        set_text("");
        return;
    }

    const vector<int> hotkeys = get_hotkeys();
    ASSERT(hotkeys.size());
    string text = make_stringf(" [<yellow>%c</yellow>] ", hotkeys[0]);
    for (auto it = m_states.begin(); it != m_states.end(); ++it)
    {
        if (it != m_states.begin())
            text += '|';

        const string col = (*it == m_state) ? "white" : "darkgrey";
        text += make_stringf("<%s>%s</%s>", col.c_str(), get_name(*it).c_str(),
                             col.c_str());
    }
    if (m_name.empty())
        text += "  ";
    else
        text += make_stringf(" %s  ", m_name.c_str());
    set_text(text);
}

#define TILES_COL 6
SkillMenu::SkillMenu() : PrecisionMenu(), m_min_coord(), m_max_coord(),
                         m_help_button(nullptr)
{
}

void SkillMenu::init_experience()
{
    if (is_set(SKMF_EXPERIENCE) && !m_skill_backup.state_saved())
    {
        m_skill_backup.save();
        if (you.auto_training)
            for (int i = 0; i < NUM_SKILLS; ++i)
            {
                // only enable currently autotraining skills, not all skills
                const skill_type sk = skill_type(i);
                if (!you.training[sk])
                    you.train[sk] = TRAINING_DISABLED;
            }
        you.auto_training = false;
        reset_training();
        you.clear_all_training_targets();
    }
}

/**
 * resolve the player's experience state at the end of the skill menu, dealing
 * with any experience applied to this skill menu instance (e.g. by a potion
 * of experience).
 *
 * @param experience_change whether to actually do the experience change, or
 *                          just do cleanup.
 */
void SkillMenu::finish_experience(bool experience_change)
{
    if (is_set(SKMF_EXPERIENCE) && m_skill_backup.state_saved())
    {
        if (experience_change)
        {
            redraw_screen();
            update_screen();
            unwind_bool change_xp_for_real(crawl_state.simulating_xp_gain, false);
            train_skills();
        }
        m_skill_backup.restore_training();
        m_skill_backup = skill_state();
    }
}

// Touch UI (06-menus.txt C14): on a phone the two skill columns do not
// fit side by side, so the second column goes under the first one and the
// screen is half as wide (help text and switches wrap onto more lines).
#ifdef __ANDROID__
static const bool _one_column = true;
#else
static const bool _one_column = false;
#endif
static const int _skill_rows = _one_column ? SK_ARR_LN * SK_ARR_COL
                                           : SK_ARR_LN;

// One column: the shown skills are packed from the top (row i = entry
// [i % SK_ARR_LN][i / SK_ARR_LN], which sits on screen line i), the
// column break becomes a blank line and the second title is left out.
// Returns how many lines the shown skills take.
static int _packed_rows(const skill_set &shown)
{
    int rows = 0;
    bool second_column = false, last_blank = true;
    for (int i = 0; i < ndisplayed_skills; ++i)
    {
        const skill_type sk = skill_display_order[i];
        if (sk == SK_COLUMN_BREAK || sk == SK_BLANK_LINE)
        {
            second_column |= sk == SK_COLUMN_BREAK;
            if (!last_blank)
                ++rows; // one blank line between groups
            last_blank = true;
            continue;
        }
        if (sk == SK_TITLE && second_column)
            continue;
        if (!is_invalid_skill(sk) && !shown.count(sk))
            continue;
        ++rows;
        last_blank = false;
    }
    return min(rows, _skill_rows);
}

// "useful / all skills" survives the re-layout that follows a switch
static int _touch_show_state = -1;
static int _touch_rows()
{
    return _packed_rows(_shown_skills(
        _touch_show_state >= 0 ? skill_menu_state(_touch_show_state)
        : Options.default_show_all_skills ? SKM_SHOW_ALL
                                          : SKM_SHOW_DEFAULT));
}
class UISkillMenu;
static UISkillMenu *_touch_skill_ui = nullptr;
// a target is being typed: the number pad shrinks the screen, but the
// skill rows must not be rebuilt under the edit box
static bool _touch_editing = false;
static void _touch_relayout();

void SkillMenu::init(int flag, int region_height)
{
    m_flags = flag;
    init_flags();

    init_experience();

#ifdef USE_TILE_LOCAL
    const int char_height = tiles.get_crt_font()->char_height();
    if (Options.tile_menu_icons)
    {
        int rows = _skill_rows, cap = Options.tile_cell_pixels;
#ifdef __ANDROID__
        // rows only for the skills shown, as tall as the menu row setting
        rows = max(8, _touch_rows());
        cap = max(cap, tiles.touch_row_height(char_height));
#endif
        line_height = min((region_height
                           - char_height * (_one_column ? 14 : 6)) / rows,
                          cap);
        set_flag(SKMF_SKILL_ICONS);
    }
    else
        line_height = char_height;
#endif

    m_min_coord.x = 1;
    m_min_coord.y = 1;
    m_pos = m_min_coord;
    m_ff = new MenuFreeform();

    m_max_coord.x = _one_column ? MIN_COLS / 2 + 3 : MIN_COLS + 1;

#ifdef USE_TILE_LOCAL
    m_max_coord.y = region_height / char_height;
    if (is_set(SKMF_SKILL_ICONS))
    {
        m_ff->set_height(line_height);
        m_max_coord.x += _one_column ? TILES_COL + 4 : 2 * TILES_COL;
    }
#else
    m_max_coord.y = region_height + 1;
#endif

    m_ff->init(m_min_coord, m_max_coord, "freeform");
    attach_object(m_ff);
    set_active_object(m_ff);

    if (is_set(SKMF_SPECIAL))
        init_title();

    m_pos.x++;
    const int col_split = MIN_COLS / 2
                          + (is_set(SKMF_SKILL_ICONS) ? TILES_COL : 0);
    for (int col = 0; col < SK_ARR_COL; ++col)
        for (int ln = 0; ln < SK_ARR_LN; ++ln)
        {
            m_skills[ln][col] = _one_column
                ? SkillMenuEntry(coord_def(m_pos.x,
                                           m_pos.y + col * SK_ARR_LN + ln))
                : SkillMenuEntry(coord_def(m_pos.x + col_split * col,
                                           m_pos.y + ln));
        }

    // one column: only the lines the shown skills use (the list is laid
    // out again when "useful / all" changes)
    m_pos.y += _one_column ? _touch_rows() : SK_ARR_LN;
#ifdef USE_TILE_LOCAL
    if (is_set(SKMF_SKILL_ICONS))
    {
        m_pos.y = tiles.to_lines(m_pos.y, line_height);
        if (_one_column)
            ++m_pos.y; // to_lines rounds down: keep the help off the list
    }
    else
        ++m_pos.y;
#endif

    init_button_row();
    --m_pos.x;
    init_switches();

    if (m_pos.y < m_max_coord.y - 1)
        shift_bottom_down();

    if (is_set(SKMF_SPECIAL))
        set_title();
    set_skills();
    set_default_help();

    if (is_set(SKMF_EXPERIENCE))
        refresh_display();

    m_highlighter = new BoxMenuHighlighter(this);
    m_highlighter->init(coord_def(-1,-1), coord_def(-1,-1), "highlighter");
    attach_object(m_highlighter);

    m_ff->set_visible(true);
    m_highlighter->set_visible(true);
    refresh_button_row();
    do_skill_enabled_check();
}

static string _format_skill_target(int target)
{
    // Use locale-sensitive decimal marker for consistency with other parts of
    // this menu.
    std::lconv *locale_data = std::localeconv();
    return make_stringf("%d%s%d", target / 10,
                            locale_data->decimal_point, target % 10);
}

static keyfun_action _keyfun_target_input(int &ch)
{
    if (ch == '-')
        return KEYFUN_BREAK; // reset to 0
    // Use the locale decimal point, because atof (used in read_skill_target)
    // is locale-sensitive, as is the output of printf code.
    // `decimal_point` on the result is guaranteed to be non-empty by the
    // standard.
    std::lconv *locale_data = std::localeconv();

    if (ch == CONTROL('K') || ch == CONTROL('D') || ch == CONTROL('W') ||
            ch == CONTROL('U') || ch == CONTROL('A') || ch == CONTROL('E') ||
            ch == CK_ENTER || ch == CK_BKSP || ch == CK_ESCAPE ||
            ch < 0 || // this should get all other special keys
            ch == *locale_data->decimal_point || isadigit(ch))
    {
        return KEYFUN_PROCESS;
    }
    return KEYFUN_IGNORE;
}

int SkillMenu::read_skill_target(skill_type sk)
{
    SkillMenuEntry *entry = find_entry(sk);
    ASSERT(entry);
    EditableTextItem *progress = entry->get_progress();
    ASSERT(progress);

    const bool base = _shown_target_is_base(sk);
    const int old_target = you.get_training_target(sk, base);
    const string prefill = old_target <= 0 ? "0"
                                           : _format_skill_target(old_target);

    progress->set_editable(true, 5);
    progress->set_highlight_colour(RED);

    // for webtiles dialog input
    progress->set_prompt(make_stringf("Enter a %sskill target for %s: ",
                                            base ? "base " : "",
                                            skill_name(sk)));
    progress->set_tag("skill_target");

#ifdef __ANDROID__
    touch_number_input touch_numbers(true); // targets like 12.5
    unwind_var<bool> editing(_touch_editing, true);
#endif
    edit_result r = progress->edit(&prefill, _keyfun_target_input);

    const char *result_buf = r.text.c_str();

    int input;
    if (r.reader_result == '-')
        input = 0;
    else if (r.reader_result || result_buf[0] == '\0')
    {
        // editing canceled
        cancel_set_target();
        return -1;
    }
    else
    {
        input = round(atof(result_buf) * 10.0);    // TODO: parse fixed point?
        if (input > 270)
        {
            // 27.0 is the maximum target
            set_help("<lightred>Your training target must be 27 or below!</lightred>");
            return -1;
        }
        else
            set_help("");
    }
    you.set_training_target(sk, input, false, base);
    cancel_set_target();
    refresh_display();
    return input;
}

void SkillMenu::clear()
{
    PrecisionMenu::clear(); // deletes m_ff, which deletes its entries
    m_switches.clear();
    m_ff = nullptr;
    m_help_button = nullptr;
    m_middle_button = nullptr;
    m_clear_targets_button = nullptr;
    m_skill_backup = skill_state();
    m_flags = 0;
}

//Public methods
void SkillMenu::clear_flag(int flag)
{
    m_flags &= ~flag;
}

bool SkillMenu::is_set(int flag) const
{
    return m_flags & flag;
}

void SkillMenu::set_flag(int flag)
{
    m_flags |= flag;
}

void SkillMenu::toggle_flag(int flag)
{
    m_flags ^= flag;
}

void SkillMenu::add_item(TextItem* item, const int size, coord_def &coord)
{
    if (coord.x + size > m_max_coord.x)
    {
        coord.x = 1;
        ++coord.y;
    }
    item->set_bounds(coord, coord_def(coord.x + size, coord.y + 1));
    item->set_visible(true);
    m_ff->attach_item(item);
    if (size)
        coord.x += size + 1;
}

void SkillMenu::cancel_help()
{
    clear_flag(SKMF_HELP);
    refresh_names();
    set_default_help();
}

/**
 * Does the player have at least one skill enabled?
 * Side effect: will set an error message in the help line if not.
 *
 * @return true if the check passes: either a skill is enabled or no skills
 *         can be enabled.
 */
bool SkillMenu::do_skill_enabled_check()
{
    if (skills_being_trained())
        return true;

    if (trainable_skills())
    {
        // Shouldn't happen, but crash rather than locking the player in the
        // menu. Training will be fixed up on load.
        ASSERT(!you.has_mutation(MUT_DISTRIBUTED_TRAINING));
        set_help("<lightred>You need to enable at least one skill.</lightred>");
        // It can be confusing if the only trainable skills are hidden. Turn on
        // SKM_SHOW_ALL if so.
        if (get_state(SKM_SHOW) == SKM_SHOW_DEFAULT)
        {
            bool showing_trainable = false;
            for (skill_type sk : _shown_skills(SKM_SHOW_DEFAULT))
                if (can_enable_skill(sk))
                {
                    showing_trainable = true;
                    break;
                }
            if (!showing_trainable)
                toggle(SKM_SHOW);
        }
        return false;
    }
    return true;
}

void SkillMenu::reset()
{
    finish_experience(false);
    clear();
}

bool SkillMenu::exit()
{
    if (crawl_state.seen_hups)
        return true;

    // Before we exit, make sure there's at least one skill enabled.
    if (!do_skill_enabled_check())
        return false;

    return true;
}

#ifdef USE_TILE_LOCAL
int SkillMenu::get_line_height()
{
    return line_height;
}
#endif

int SkillMenu::get_raw_skill_level(skill_type sk)
{
    return m_skill_backup.skills[sk];
}

int SkillMenu::get_saved_skill_level(skill_type sk, bool real)
{
    if (real)
        return m_skill_backup.real_skills[sk];
    else
        return m_skill_backup.changed_skills[sk];
}

skill_menu_state SkillMenu::get_state(skill_menu_switch sw)
{
    if (is_set(SKMF_EXPERIENCE))
    {
        switch (sw)
        {
        case SKM_MODE:  return SKM_MODE_MANUAL;
        case SKM_DO:    return SKM_DO_FOCUS;
        case SKM_VIEW:  return SKM_VIEW_NEW_LEVEL;
        default:        return !m_switches[sw] ? SKM_NONE
                                               : m_switches[sw]->get_state();
        }
    }
    else if (!m_switches[sw])
    {
        if (you.has_mutation(MUT_DISTRIBUTED_TRAINING))
        {
            switch (sw)
            {
            case SKM_MODE:  return SKM_MODE_MANUAL;
            case SKM_DO:    return SKM_DO_FOCUS;
            case SKM_SHOW:  return SKM_SHOW_ALL;
            default:        return SKM_NONE;
            }
        }
        else
            return SKM_NONE;
    }
    else
        return m_switches[sw]->get_state();
}

void SkillMenu::set_target_mode()
{
    if (get_state(SKM_VIEW) != SKM_VIEW_TARGETS && m_switches[SKM_VIEW])
    {
        m_switches[SKM_VIEW]->set_state(SKM_VIEW_TARGETS);
        m_switches[SKM_VIEW]->update();
        refresh_display();
    }
    set_flag(SKMF_SET_TARGET);
    refresh_names();
}

void SkillMenu::cancel_set_target()
{
    clear_flag(SKMF_SET_TARGET);
    refresh_names();
}

void SkillMenu::clear_targets()
{
    if (get_state(SKM_VIEW) != SKM_VIEW_TARGETS)
        return;
    you.clear_all_training_targets();
    refresh_display();
}

void SkillMenu::help()
{
    if (!is_set(SKMF_HELP))
    {
        string text;
        if (is_set(SKMF_SIMPLE))
            text = hints_skills_description_info();
        else
            text = "Press the letter of a skill to read its description.\n"
                   "Press <w>?</w> for a general explanation"
                   " of skilling and the various toggles.";
        set_help(text);
    }
    else
    {
        if (!is_set(SKMF_SIMPLE))
            show_skill_menu_help();
        set_default_help();
    }
    toggle_flag(SKMF_HELP);
    refresh_names();
}

void SkillMenu::select(skill_type sk, int keyn)
{
    if (is_set(SKMF_HELP))
        show_description(sk);
    else if (skm.get_state(SKM_VIEW) == SKM_VIEW_TARGETS
                                            && skm.is_set(SKMF_SET_TARGET))
    {
        read_skill_target(sk);
    }
    else if (get_state(SKM_DO) == SKM_DO_PRACTISE
             || get_state(SKM_DO) == SKM_DO_FOCUS)
    {
        toggle_practise(sk, keyn);
        if (get_state(SKM_VIEW) == SKM_VIEW_TRAINING || is_set(SKMF_EXPERIENCE)
            || keyn >= 'A' && keyn <= 'Z')
        {
            refresh_display();
        }
    }
}

void SkillMenu::toggle(skill_menu_switch sw)
{
    if (!m_switches[sw]->toggle())
        return;

    // XXX: should use a pointer instead.
    FixedVector<training_status, NUM_SKILLS> tmp;

    switch (sw)
    {
    case SKM_MODE:
        you.auto_training = !you.auto_training;
        // TODO: these are probably now redundant
        Options.default_manual_training = !you.auto_training;
        Options.prefs_dirty = true;

        // Switch the skill train state with the saved version.
        tmp = you.train;
        you.train = you.train_alt;
        you.train_alt = tmp;

        reset_training();
        break;
    case SKM_DO:
        you.skill_menu_do = get_state(SKM_DO);
        refresh_names();
        if (m_ff->get_active_item() != nullptr
            && !m_ff->get_active_item()->can_be_highlighted())
        {
            m_ff->activate_default_item();
        }
        break;
    case SKM_SHOW:
        set_skills();
#ifdef __ANDROID__
        // the packed list changed length: lay the screen out again
        _touch_show_state = get_state(SKM_SHOW);
        _touch_relayout();
#endif
        break;
    case SKM_VIEW:
        you.skill_menu_view = get_state(SKM_VIEW);
        break;
    case SKM_LEVEL: break;
    }
    refresh_display();
    set_help(m_switches[sw]->get_help());
}

// Private methods
SkillMenuEntry* SkillMenu::find_entry(skill_type sk)
{
    for (int col = 0; col < SK_ARR_COL; ++col)
        for (int ln = 0; ln < SK_ARR_LN; ++ln)
            if (m_skills[ln][col].get_skill() == sk)
                return &m_skills[ln][col];

    return nullptr;
}

void SkillMenu::init_flags()
{
    if (crawl_state.game_is_hints_tutorial())
        set_flag(SKMF_SIMPLE);
    else
        set_flag(SKMF_APTITUDE);

    for (unsigned int i = 0; i < NUM_SKILLS; ++i)
    {
        skill_type type = skill_type(i);
        if (you.skill(type, 10) > you.skill(type, 10, true))
            set_flag(SKMF_ENHANCED);
        else if (you.skill(type, 10) < you.skill(type, 10, true))
            set_flag(SKMF_REDUCED);
    }
}

void SkillMenu::init_title()
{
    m_title = new NoSelectTextItem();
    m_title->set_bounds(m_pos,
                        coord_def(m_max_coord.x, m_pos.y + 1));
    ++m_pos.y;
    m_title->set_fg_colour(WHITE);
    m_ff->attach_item(m_title);
    m_title->set_visible(true);
}

void SkillMenu::init_button_row()
{
    m_help = new FormattedTextItem();
    int help_height = _one_column ? 6 : 3; // narrow: the text wraps more
    if (is_set(SKMF_SIMPLE))
    {
        // We just assume that the player won't learn too many skills while
        // in tutorial/hint mode.
        m_pos.y -= 1;
        help_height += 2;
    }

    m_help->set_bounds(m_pos, coord_def(m_max_coord.x, m_pos.y + help_height));
    m_pos.y += help_height;
    m_ff->attach_item(m_help);
    m_help->set_fg_colour(LIGHTGREY);
    m_help->set_visible(true);

    if (!is_set(SKMF_SPECIAL))
    {
        // left button always display help.
        m_help_button = new FormattedTextItem();
        m_help_button->set_id(SKM_HELP);
        m_help_button->add_hotkey('?');
        m_help_button->set_highlight_colour(YELLOW);
        add_item(m_help_button, 23, m_pos);

        // middle button is used to display [a-z] legends, and also to set a
        // skill target in the proper mode.
        m_middle_button = new FormattedTextItem();
        m_middle_button->add_hotkey('=');
        m_middle_button->set_id(SKM_SET_TARGET);
        m_middle_button->set_highlight_colour(YELLOW);
        add_item(m_middle_button, 24, m_pos);

        // right button is either blank or shows target clearing options.
        m_clear_targets_button = new FormattedTextItem();
        m_clear_targets_button->set_id(SKM_CLEAR_TARGETS);
        m_clear_targets_button->add_hotkey('-');
        m_clear_targets_button->set_highlight_colour(YELLOW);
        add_item(m_clear_targets_button, 25, m_pos);
        refresh_button_row();
    }
}

void SkillMenu::init_switches()
{
    SkillMenuSwitch* sw;
    if (!you.has_mutation(MUT_DISTRIBUTED_TRAINING))
    {
        sw = new SkillMenuSwitch("mode", '/');
        m_switches[SKM_MODE] = sw;
        sw->add(SKM_MODE_AUTO);
        if (!is_set(SKMF_SPECIAL) && !is_set(SKMF_SIMPLE))
            sw->add(SKM_MODE_MANUAL);
        if (!you.auto_training)
            sw->set_state(SKM_MODE_MANUAL);
        sw->update();
        sw->set_id(SKM_MODE);
        add_item(sw, sw->size(), m_pos);

        sw = new SkillMenuSwitch("skill", '|');
        m_switches[SKM_DO] = sw;
        if (!is_set(SKMF_EXPERIENCE)
            && (is_set(SKMF_SIMPLE) || Options.skill_focus != SKM_FOCUS_ON))
        {
            sw->add(SKM_DO_PRACTISE);
        }
        if (!is_set(SKMF_SIMPLE) && Options.skill_focus != SKM_FOCUS_OFF)
            sw->add(SKM_DO_FOCUS);

        sw->set_state(you.skill_menu_do);
        sw->add_hotkey('\t');
        sw->update();
        sw->set_id(SKM_DO);
        add_item(sw, sw->size(), m_pos);

        sw = new SkillMenuSwitch("skills", '*');
        m_switches[SKM_SHOW] = sw;
        sw->add(SKM_SHOW_DEFAULT);
        if (!is_set(SKMF_SIMPLE))
        {
            sw->add(SKM_SHOW_ALL);
            if (Options.default_show_all_skills)
                sw->set_state(SKM_SHOW_ALL);
#ifdef __ANDROID__
            if (_touch_show_state >= 0)
                sw->set_state(skill_menu_state(_touch_show_state));
#endif
        }
        sw->update();
        sw->set_id(SKM_SHOW);
        add_item(sw, sw->size(), m_pos);
    }

    if (is_set(SKMF_CHANGED))
    {
        sw = new SkillMenuSwitch("level", '_');
        m_switches[SKM_LEVEL] = sw;
        sw->add(SKM_LEVEL_ENHANCED);
        sw->add(SKM_LEVEL_NORMAL);
        sw->update();
        sw->set_id(SKM_LEVEL);
        add_item(sw, sw->size(), m_pos);
    }

    sw = new SkillMenuSwitch("", '!');
    m_switches[SKM_VIEW] = sw;
    if (!is_set(SKMF_SPECIAL) || you.wizard)
    {
        sw->add(SKM_VIEW_TRAINING);

        sw->add(SKM_VIEW_COST);

        if (!you.auto_training)
            sw->set_state(SKM_VIEW_COST);

        if (!you.has_mutation(MUT_DISTRIBUTED_TRAINING))
            sw->add(SKM_VIEW_TARGETS);
    }

    if (you.wizard)
    {
        sw->add(SKM_VIEW_PROGRESS);
        sw->add(SKM_VIEW_POINTS);
    }

    if (is_set(SKMF_SPECIAL))
    {
        sw->add(SKM_VIEW_NEW_LEVEL);
        sw->set_state(SKM_VIEW_NEW_LEVEL);
    }
    else
        sw->set_state(you.skill_menu_view);

    sw->update();
    sw->set_id(SKM_VIEW);
    add_item(sw, sw->size(), m_pos);
}

void SkillMenu::refresh_display()
{
    if (is_set(SKMF_EXPERIENCE))
    {
        // train_skills mutates you.training (when 27 is reached), so save and
        // restore it. We cannot use m_skill_backup.restore_training here,
        // because that respects our skills, and when displaying the menu we
        // need to have updated skill values and the old training values.
        const FixedVector<unsigned int, NUM_SKILLS> saved_training = you.training;
        train_skills(true);
        you.training = saved_training;
    }

    for (int ln = 0; ln < SK_ARR_LN; ++ln)
        for (int col = 0; col < SK_ARR_COL; ++col)
            m_skills[ln][col].refresh(true);

    if (is_set(SKMF_EXPERIENCE))
        m_skill_backup.restore_levels();
    refresh_button_row();
}

void SkillMenu::refresh_button_row()
{
    if (is_set(SKMF_SPECIAL))
        return;
    const string helpstring = "[<yellow>?</yellow>] ";
    const string azstring = "[<yellow>a</yellow>-<yellow>z</yellow>] ";

    string legend = is_set(SKMF_SIMPLE) ? "Skill descriptions" : "Help";
    string midlegend = "";
    string clearlegend = "";
    if (is_set(SKMF_HELP))
    {
        legend = is_set(SKMF_SIMPLE) ? "Return to skill selection"
                 : "<w>Help</w>";
        midlegend = azstring + "skill descriptions";
    }
    else if (!is_set(SKMF_SIMPLE) && get_state(SKM_VIEW) == SKM_VIEW_TARGETS)
    {
        if (is_set(SKMF_SET_TARGET))
        {
            midlegend = azstring + "set skill target";
            clearlegend = "[<yellow>-</yellow>] clear selected target";
        }
        else
        {
            midlegend = "[<yellow>=</yellow>] set a skill target";
            clearlegend = "[<yellow>-</yellow>] clear all targets";
        }
    }
    else if (!you.has_mutation(MUT_DISTRIBUTED_TRAINING)) // SKM_VIEW_TARGETS unavailable for Gn
        midlegend = "[<yellow>=</yellow>] set a skill target";

    m_help_button->set_text(helpstring + legend);
    m_middle_button->set_text(midlegend);
    m_clear_targets_button->set_text(clearlegend + "\n");
}

void SkillMenu::refresh_names()
{
    SkillMenuEntry::m_letter = '9';
    bool default_set = false;
    for (int col = 0; col < SK_ARR_COL; ++col)
        for (int ln = 0; ln < SK_ARR_LN; ++ln)
        {
            SkillMenuEntry& skme = m_skills[ln][col];
            if (!default_set && skme.is_selectable())
            {
                m_ff->set_default_item(skme.get_name_item());
                default_set = true;
            }
            skme.set_name(false);
        }
    set_links();
    if (m_ff->get_active_item() != nullptr
        && !m_ff->get_active_item()->can_be_highlighted())
    {
        m_ff->activate_default_item();
    }
    refresh_button_row();
}

void SkillMenu::set_default_help()
{
    string text;
    if (is_set(SKMF_EXPERIENCE))
    {
        text = "Select the skills you want to be trained. "
               "The chosen skills will be raised to the level shown in "
               "<cyan>cyan</cyan>.";
    }
    else if (is_set(SKMF_SIMPLE))
        text = hints_skills_info();
    else
    {
        if (!is_set(SKMF_MANUAL))
            text = m_switches[SKM_VIEW]->get_help();

        if (get_state(SKM_LEVEL) == SKM_LEVEL_ENHANCED)
            text += m_switches[SKM_LEVEL]->get_help() + " ";
        else
            text += "The species aptitude is in <white>white</white>. ";

        if (is_set(SKMF_MANUAL))
            text += "Bonus from skill manuals is in <lightred>red</lightred>. ";
    }

    m_help->set_text(text);
}

void SkillMenu::set_help(string msg)
{
    if (msg.empty())
        set_default_help();
    else
        m_help->set_text(msg);
}

void SkillMenu::set_skills()
{
    int previous_active;
    if (m_ff->get_active_item() != nullptr)
        previous_active = m_ff->get_active_item()->get_id();
    else
        previous_active = -1;

    SkillMenuEntry::m_letter = '9';
    bool default_set = false;
    clear_flag(SKMF_MANUAL);

    int col = 0, ln = 0;
    skill_type last_sk = SK_NONE;

    const skill_set shown = _shown_skills(get_state(SKM_SHOW));

    for (int i = 0; i < ndisplayed_skills; ++i)
    {
        skill_type sk = skill_display_order[i];
        if (_one_column && (ln >= SK_ARR_LN))
        {
            // packed: carry on in the next column (the next screen lines)
            ln = 0;
            if (++col >= SK_ARR_COL)
                break;
        }
        SkillMenuEntry& skme = m_skills[ln][col];

        if (_one_column && (sk == SK_COLUMN_BREAK || sk == SK_BLANK_LINE))
        {
            if (col + ln > 0 && !is_invalid_skill(last_sk))
            {
                skme.set_skill(); // one blank line between groups
                last_sk = SK_BLANK_LINE;
                ++ln;
            }
            continue;
        }
        if (_one_column && sk == SK_TITLE
            && i > 0 && skill_display_order[i - 1] == SK_COLUMN_BREAK)
        {
            continue; // one title is enough
        }

        if (sk == SK_COLUMN_BREAK)
        {
            while (ln < SK_ARR_LN)
            {
                m_skills[ln][col].set_skill();
                ln++;
            }
            col++;
            ln = 0;
            continue;
        }
        else if (!is_invalid_skill(sk) && !shown.count(sk))
            continue;
        else
        {
            skme.set_skill(sk);
            last_sk = sk;
            if (!default_set && skme.is_selectable())
            {
                m_ff->set_default_item(skme.get_name_item());
                default_set = true;
            }
        }
        ++ln;
    }
    if (_one_column)
    {
        // clear what is left from a longer list (useful <-> all)
        for (; col < SK_ARR_COL; ++col, ln = 0)
            for (; ln < SK_ARR_LN; ++ln)
                m_skills[ln][col].set_skill();
    }
    if (previous_active != -1)
        m_ff->set_active_item(previous_active);

    set_links();
}

void SkillMenu::toggle_practise(skill_type sk, int keyn)
{
    ASSERT(!is_useless_skill(sk));
    if (keyn >= 'A' && keyn <= 'Z')
        you.train.init(TRAINING_DISABLED);
    if (get_state(SKM_DO) == SKM_DO_PRACTISE)
        set_training_status(sk, you.train[sk] ? TRAINING_DISABLED : TRAINING_ENABLED);
    else if (get_state(SKM_DO) == SKM_DO_FOCUS)
        set_training_status(sk, (training_status)((you.train[sk] + 1) % NUM_TRAINING_STATUSES));
    else
        die("Invalid state.");
    reset_training();
    if (is_magic_skill(sk) && you.has_mutation(MUT_INNATE_CASTER))
    {
        // This toggles every single magic skill, so let's just regenerate the display.
        refresh_display();
        return;
    }

    // Otherwise, only toggle the affected skill button.
    SkillMenuEntry* skme = find_entry(sk);
    skme->set_name(true);
    const vector<int> hotkeys = skme->get_name_item()->get_hotkeys();

    if (!hotkeys.empty())
    {
        int letter;
        letter = hotkeys[0];
        ASSERT(letter != '9'); // if you get here, make the skill menu smaller
        if (letter == 'z')
            letter = '0';
        else
            ++letter;

        MenuItem* next_item = m_ff->find_item_by_hotkey(letter);
        if (next_item != nullptr)
        {
            if (m_ff->get_active_item() != nullptr && keyn == CK_ENTER)
                m_ff->set_active_item(next_item);
            else
                m_ff->set_default_item(next_item);
        }
    }
}

void SkillMenu::set_title()
{
    string t;
    if (is_set(SKMF_EXPERIENCE))
    {
        t = "You have gained great experience. "
            "Select the skills to train.";
    }

    m_title->set_text(t);
}

void SkillMenu::shift_bottom_down()
{
    const coord_def down(0, 1);
    m_help->move(down);
    for (auto &entry : m_switches)
        entry.second->move(down);

    if (m_help_button)
    {
        m_help_button->move(down);
        m_middle_button->move(down);
        m_clear_targets_button->move(down);
    }
}

void SkillMenu::show_description(skill_type sk)
{
    describe_skill(sk);
}

TextItem* SkillMenu::find_closest_selectable(int start_ln, int col)
{
    int delta = 0;
    while (1)
    {
        int ln_up = max(0, start_ln - delta);
        int ln_down = min(SK_ARR_LN, start_ln + delta);
        if (m_skills[ln_up][col].is_selectable())
            return m_skills[ln_up][col].get_name_item();
        else if (m_skills[ln_down][col].is_selectable())
            return m_skills[ln_down][col].get_name_item();
        else if (ln_up == 0 && ln_down == SK_ARR_LN)
            return nullptr;

        ++delta;
    }
}

void SkillMenu::set_links()
{
    TextItem* top_left = nullptr;
    TextItem* top_right = nullptr;
    TextItem* bottom_left = nullptr;
    TextItem* bottom_right = nullptr;

    for (int ln = 0; ln < SK_ARR_LN; ++ln)
    {
        if (m_skills[ln][0].is_selectable())
        {
            TextItem* left = m_skills[ln][0].get_name_item();
            left->set_link_up(nullptr);
            left->set_link_down(nullptr);
            left->set_link_right(find_closest_selectable(ln, 1));
            if (top_left == nullptr)
                top_left = left;
            bottom_left = left;
        }
        if (m_skills[ln][1].is_selectable())
        {
            TextItem* right = m_skills[ln][1].get_name_item();
            right->set_link_up(nullptr);
            right->set_link_down(nullptr);
            right->set_link_left(find_closest_selectable(ln, 0));
            if (top_right == nullptr)
                top_right = right;
            bottom_right = right;
        }
    }
    if (top_left != nullptr)
    {
        top_left->set_link_up(bottom_right);
        bottom_left->set_link_down(top_right);
    }
    if (top_right != nullptr)
    {
        top_right->set_link_up(bottom_left);
        bottom_right->set_link_down(top_left);
    }
}

class UISkillMenu : public Widget
{
public:
    UISkillMenu(int _flag) : flag(_flag) { _touch_skill_ui = this; };
    ~UISkillMenu()
    {
        if (_touch_skill_ui == this)
            _touch_skill_ui = nullptr;
    };
    void relayout() { _queue_allocation(); }

    virtual void _render() override;
    virtual SizeReq _get_preferred_size(Direction dim, int prosp_width) override;
    virtual void _allocate_region() override;
#ifdef USE_TILE_LOCAL
    virtual bool on_event(const Event& ev) override;
#endif

protected:
    int flag;
};

static void _touch_relayout()
{
    if (_touch_skill_ui)
        _touch_skill_ui->relayout();
}

SizeReq UISkillMenu::_get_preferred_size(Direction dim, int /*prosp_width*/)
{
#ifdef USE_TILE_LOCAL
    SizeReq ret;
    if (!dim)
        ret = _one_column ? SizeReq{ 56, 56 } : SizeReq{ 90, 90 };
    else
        ret = _one_column ? SizeReq{ _skill_rows + 14, _skill_rows + 30 }
                          : SizeReq{ 25, 38 };

    const FontWrapper* font = tiles.get_crt_font();
    const int f = !dim ? font->char_width() : font->char_height();
    ret.min *= f;
    ret.nat *= f;

    return ret;
#else
    if (!dim)
        return { 80, 80 };
    else
        return { 24, 24 };
#endif
}

void UISkillMenu::_allocate_region()
{
    if (_touch_editing)
        return; // keep the rows (see _touch_editing); laid out again after
    skm.reset();
    skm.init(flag, m_region.height);
}

void UISkillMenu::_render()
{
#ifdef USE_TILE_LOCAL
    GLW_3VF t = {(float)m_region.x, (float)m_region.y, 0}, s = {1, 1, 1};
    glmanager->set_transform(t, s);
#endif
    skm.draw_menu();
#ifdef USE_TILE_LOCAL
    glmanager->reset_transform();
#endif
}

#ifdef USE_TILE_LOCAL
bool UISkillMenu::on_event(const Event& ev)
{
    if (ev.type() != Event::Type::MouseMove
     && ev.type() != Event::Type::MouseDown
     && ev.type() != Event::Type::MouseWheel)
    {
        return Widget::on_event(ev);
    }

    const auto mouse_event = static_cast<const MouseEvent&>(ev);

    wm_mouse_event mev = ui::to_wm_event(mouse_event);
    mev.px -= m_region.x;
    mev.py -= m_region.y;

    int key = skm.handle_mouse(mev);
#ifdef __ANDROID__
    if (_touch_describe_pending != SK_NONE)
    {
        const skill_type sk = _touch_describe_pending;
        _touch_describe_pending = SK_NONE;
        // the description gets its own bar: Close, and (for skills that
        // have them) the spell failure details ('!' toggles them)
        {
            string details;
            get_skill_description(sk, false, &details);
            vector<string> labels, sends;
            if (!details.empty())
            {
                labels.push_back("Spell failure details (on / off)");
                sends.push_back("!");
            }
            touch_choice_popup bar("", labels, sends, "Close", "\x1b",
                                   true);
            describe_skill(sk);
        }
        _touch_skill_bar(); // the skill screen's own bar again
        return true;
    }
#endif
    if (key && key != CK_NO_KEY)
    {
        wm_keyboard_event fake_key = {0};
        fake_key.keysym.sym = key;
        KeyEvent key_ev(Event::Type::KeyDown, fake_key);
        Widget::on_event(key_ev);
    }

    if (ev.type() == Event::Type::MouseMove)
        _expose();

    return true;
}
#endif

#ifdef __ANDROID__
// Touch UI (06-menus.txt C14): the switches at the bottom of the skills
// screen ("[/] auto|manual mode" ...) are small text; Android shows them as
// a bar of real buttons along the bottom. Each button sends the switch's
// key, and its label shows the current state. Shown again after every key
// so the labels follow the game.
static void _touch_skill_bar()
{
    vector<string> labels, sends;
    if (skm.touch_has_switch(SKM_MODE))
    {
        labels.push_back(skm.get_state(SKM_MODE) == SKM_MODE_AUTO
                         ? "Mode: Auto" : "Mode: Manual");
        sends.push_back("/");
    }
    if (skm.touch_has_switch(SKM_SHOW))
    {
        labels.push_back(skm.get_state(SKM_SHOW) == SKM_SHOW_ALL
                         ? "Show: All" : "Show: Useful");
        sends.push_back("*");
    }
    const bool special = skm.is_set(SKMF_SPECIAL);
    if (skm.touch_has_switch(SKM_VIEW) && !special)
    {
        const skill_menu_state v = skm.get_state(SKM_VIEW);
        labels.push_back(v == SKM_VIEW_COST    ? "View: Cost" :
                         v == SKM_VIEW_TARGETS ? "View: Targets"
                                               : "View: Training");
        sends.push_back("!");
    }
    if (!special && !skm.is_set(SKMF_SIMPLE)
        && !you.has_mutation(MUT_DISTRIBUTED_TRAINING))
    {
        labels.push_back(skm.is_set(SKMF_SET_TARGET) ? "Tap a skill…"
                                                     : "Set target");
        sends.push_back("=");
        if (skm.get_state(SKM_VIEW) == SKM_VIEW_TARGETS)
        {
            labels.push_back("~Clear all targets");
            sends.push_back("-");
        }
    }
    if (!special)
    {
        labels.push_back(skm.is_set(SKMF_HELP) ? "~Back to skills"
                                               : "~Help");
        sends.push_back("?");
    }
    jni_choice_popup_show("", labels, sends,
                          special ? "Done" : "Close", "\x1b", true);
}
#endif

#if defined(__ANDROID__) && defined(USE_TILE_LOCAL)
// ===================================================================
// Touch UI (01-design-decisions 37): the skills screen as cards. One card
// per skill under gold group headings: icon, name, level, a second line
// (training % / cost / target, and the aptitude), a bar to the next
// level and an OFF / TRAIN / FOCUS badge; tap = next state, hold = read
// about it. The game's switches are segmented buttons at the top. The
// potion of experience keeps the game's own screen (SKMF_EXPERIENCE).
// ===================================================================

static const VColour _ts_green(143, 211, 106, 255), _ts_magenta(214, 140, 214, 255),
                     _ts_offtext(154, 143, 122, 255);

// a thin bar: progress to the next level
class TouchSkillBar : public Widget
{
public:
    void set(int pct, bool dim)
    {
        m_pct = pct;
        m_dim = dim;
        _queue_allocation();
    }
    void _render() override { m_buf.draw(); }
    SizeReq _get_preferred_size(Direction dim, int) override
    {
        const int h = max(4, touch_card_pad() * 2 / 3);
        return dim ? SizeReq{ h, h } : SizeReq{ 0, 0 };
    }
    void _allocate_region() override
    {
        m_buf.clear();
        const ui::Region &r = m_region;
        m_buf.add(r.x, r.y, r.ex(), r.ey(), VColour(58, 50, 38, 255));
        const int w = r.width * max(0, min(100, m_pct)) / 100;
        if (w > 0)
        {
            m_buf.add(r.x, r.y, r.x + w, r.ey(),
                      m_dim ? VColour(107, 96, 79, 255) : touch_gold);
        }
    }
private:
    int m_pct = 0;
    bool m_dim = false;
    ShapeBuffer m_buf;
};

// OFF / TRAIN / FOCUS / MAX
class TouchSkillBadge : public Widget
{
public:
    TouchSkillBadge() : m_font(touch_card_font(true, 80))
    {
        if (!m_font)
            m_font = tiles.get_crt_font();
        m_text_buf = make_unique<FontBuffer>(m_font);
    }
    void set(const string &text, VColour bg, VColour border, VColour fg)
    {
        m_text = text;
        m_bg = bg;
        m_border = border;
        m_fg = fg;
        _queue_allocation();
    }
    void _render() override
    {
        m_buf.draw();
        m_text_buf->draw();
    }
    SizeReq _get_preferred_size(Direction dim, int) override
    {
        const int pad = touch_card_pad();
        const int n = dim ? m_font->char_height() + pad
                          : m_font->string_width("FOCUS") + pad * 2;
        return { n, n };
    }
    void _allocate_region() override
    {
        m_buf.clear();
        m_text_buf->clear();
        if (m_text.empty())
            return;
        const ui::Region &r = m_region;
        m_buf.add(r.x, r.y, r.ex(), r.ey(), m_border);
        m_buf.add(r.x + 1, r.y + 1, r.ex() - 1, r.ey() - 1, m_bg);
        const int tw = m_font->string_width(m_text.c_str());
        m_text_buf->add(m_text, m_fg, r.x + (r.width - tw) / 2,
                        r.y + (r.height - (int)m_font->char_height()) / 2);
    }
private:
    FontWrapper *m_font;
    unique_ptr<FontBuffer> m_text_buf;
    ShapeBuffer m_buf;
    string m_text;
    VColour m_bg, m_border, m_fg;
};

struct ts_card
{
    skill_type sk;
    MenuButton *btn;
    Image *icon;
    Text *name;
    TouchLabel *level, *line2, *line3, *target;
    TouchSkillBar *bar;
    TouchSkillBadge *badge;
};

// ids of the screen's own buttons (skills use their skill_type)
enum
{
    TS_VIEW_TRAINING = 1000, TS_VIEW_COST, TS_VIEW_TARGETS,
    TS_MODE_AUTO, TS_MODE_MANUAL, TS_SHOW_USEFUL, TS_SHOW_ALL,
};

struct touch_skills
{
    vector<ts_card> cards;
    vector<MenuButton*> segs;
    TouchLabel *status = nullptr;
    bool target_mode = false;
    bool rebuild = false, done = false;
    skill_type describe = SK_NONE, target = SK_NONE;
    bool help = false;
    string message;

    static bool gnoll() { return you.has_mutation(MUT_DISTRIBUTED_TRAINING); }
    static bool simple() { return crawl_state.game_is_hints_tutorial(); }
    static skill_menu_state view()
    {
        const skill_menu_state v = skill_menu_state(you.skill_menu_view);
        if (v == SKM_VIEW_COST || v == SKM_VIEW_TARGETS && !gnoll())
            return v;
        return SKM_VIEW_TRAINING;
    }
    static bool show_all()
    {
        if (gnoll())
            return true;
        if (simple())
            return false;
        return _touch_show_state >= 0 ? _touch_show_state == SKM_SHOW_ALL
                                      : Options.default_show_all_skills;
    }
    static bool can_toggle(skill_type sk)
    {
        return !gnoll() && you.skills[sk] < MAX_SKILL_LEVEL
               && !is_useless_skill(sk);
    }
    // why a shown skill can't be switched ("" if it can), as of now
    static string why_not(skill_type sk)
    {
        if (gnoll())
            return "Gnolls train every skill at once";
        if (you.skills[sk] >= MAX_SKILL_LEVEL)
            return string(skill_name(sk)) + " is mastered: it can't go higher";
        if (is_forbidden_skill(sk))
            return god_name(you.religion) + " forbids training magic";
        if (is_useless_skill(sk))
            return "You can't train " + string(skill_name(sk));
        return "";
    }
};

static touch_skills *_ts = nullptr;

// the shown target: the base one unless only the modified one is set
static bool _ts_target_base(skill_type sk)
{
    const bool base = false;
    if (!you.get_training_target(sk, base)
        && you.get_training_target(sk, !base)
        && you.skill(sk, 10, true, false) == you.skill(sk, 10, false, false))
    {
        return !base;
    }
    return base;
}

static void _ts_refresh()
{
    touch_skills &ts = *_ts;
    for (ts_card &c : ts.cards)
    {
        const skill_type sk = c.sk;
        const bool mastered = you.skills[sk] >= MAX_SKILL_LEVEL;
        const bool on = you.train[sk] != TRAINING_DISABLED;
        const int real = you.skill(sk, 10, true), shown = you.skill(sk, 10);

        c.icon->set_tile(tile_def(tileidx_skill(sk,
            mastered ? TRAINING_MASTERED
            : you.training[sk] == TRAINING_DISABLED && !touch_skills::gnoll()
              ? TRAINING_INACTIVE : you.train[sk])));
        c.name->set_text(formatted_string(skill_name(sk),
                                          on || mastered || touch_skills::gnoll()
                                          ? WHITE : LIGHTGREY));
        c.level->set_text(mastered ? to_string(shown / 10)
                                   : make_stringf("%.1f", shown / 10.0));
        c.level->set_colour(shown > real ? _ts_green
                            : shown < real ? _ts_magenta
                            : on || touch_skills::gnoll() ? touch_gold
                                                          : _ts_offtext);

        // line 2: training and aptitude; line 3: cost and target
        string line;
        if (mastered)
            line = "Mastered";
        else
        {
            line = you.training[sk] ? make_stringf("Training %d%%",
                                                   you.training[sk])
                 : you.train[sk] == TRAINING_DISABLED ? "Not training"
                 : you.auto_training ? "Trains when you use it"
                                     : "Training 0%";
        }
        const int apt = species_apt(sk, you.species);
        line += make_stringf(" \u00b7 Aptitude %s%d", apt > 0 ? "+" : "", apt);
        if (you.skill_manual_points[sk])
            line += " (manual +4)";
        // a skill that can't be switched says why (not mastered: "MAX" does)
        const bool blocked = !mastered && !touch_skills::gnoll()
                             && !touch_skills::can_toggle(sk);
        if (blocked)
            line = touch_skills::why_not(sk);
        c.line2->set_text(line);
        c.line2->set_colour(blocked ? VColour(232, 128, 106, 255) : touch_dim);
        if (blocked)
        {
            c.name->set_text(formatted_string(skill_name(sk), LIGHTGREY));
            c.level->set_colour(_ts_offtext);
        }

        const float cost = scaled_skill_cost(sk);
        string line3 = mastered || cost <= 0 ? ""
                     : make_stringf("Cost %.*f", cost < 100 ? 1 : 0, cost);
        if (shown != real)
        {
            line3 += make_stringf("%s%s from %.1f", line3.empty() ? "" : " \u00b7 ",
                                  shown > real ? "boosted" : "lowered",
                                  real / 10.0);
        }
        c.line3->set_text(line3);
        const int t = touch_skills::gnoll() ? 0
                    : you.get_training_target(sk, _ts_target_base(sk));
        c.target->set_text(t ? (line3.empty() ? "" : " \u00b7 ")
                               + string("Target ") + _format_skill_target(t)
                             : "");

        c.bar->set(mastered ? 100 : get_skill_percentage(sk), !on);

        if (mastered)
            c.badge->set("MAX", VColour(23, 20, 15, 255), touch_gold, touch_gold);
        else if (touch_skills::gnoll())
            c.badge->set("", VColour(), VColour(), VColour());
        else if (blocked)
            c.badge->set("NO", VColour(23, 20, 15, 255),
                         VColour(61, 53, 42, 255), VColour(232, 128, 106, 255));
        else if (you.train[sk] == TRAINING_FOCUSED)
            c.badge->set("FOCUS", touch_gold, touch_gold, VColour(26, 20, 8, 255));
        else if (on)
            c.badge->set("TRAIN", VColour(29, 42, 20, 255),
                         VColour(79, 122, 53, 255), _ts_green);
        else
            c.badge->set("OFF", VColour(23, 20, 15, 255),
                         VColour(61, 53, 42, 255), VColour(138, 127, 108, 255));
    }
    for (MenuButton *b : ts.segs)
    {
        const int id = b->id;
        const bool chosen =
            id == TS_MODE_AUTO ? you.auto_training
          : id == TS_MODE_MANUAL ? !you.auto_training
          : id == TS_SHOW_USEFUL ? !touch_skills::show_all()
          : touch_skills::show_all();
        if (b->touch_chosen != chosen)
        {
            b->touch_chosen = chosen;
            b->_queue_allocation();
        }
    }
    if (ts.status)
    {
        ts.status->set_text(!ts.message.empty() ? ts.message
            : ts.target_mode ? "Tap a skill to set its target"
            : touch_skills::gnoll()
              ? "Your experience trains all skills \u00b7 hold one to read"
                " about it"
              : "Tap a skill: off \u2192 train \u2192 focus \u00b7 hold to"
                " read about it");
        ts.status->set_colour(ts.message.empty() && !ts.target_mode
                              ? touch_dim : touch_gold);
    }
}

static void _ts_bar()
{
    vector<string> labels, sends;
    if (!touch_skills::gnoll())
    {
        labels.push_back(_ts && _ts->target_mode ? "~Cancel target"
                                                 : "Set target");
        sends.push_back("=");
        bool any = false;
        for (skill_type sk = SK_FIRST_SKILL; sk < NUM_SKILLS; ++sk)
            any |= you.get_training_target(sk, true)
                   || you.get_training_target(sk, false);
        if (any)
        {
            labels.push_back("~Clear all targets");
            sends.push_back("-");
        }
    }
    labels.push_back("~Help");
    sends.push_back("?");
    jni_choice_popup_show("", labels, sends, "Close", "\x1b", true);
}

// the group headings: the game's own groups (skill_display_order)
static const char *_ts_group_name(int group)
{
    static const char *names[] = {
        "FIGHTING", "WEAPONS (STRENGTH)", "WEAPONS (DEXTERITY)", "DEFENCE",
        "MAGIC", "SPELL SCHOOLS", "OTHER POWERS" };
    return group < (int)ARRAYSZ(names) ? names[group] : "";
}

static shared_ptr<MenuButton> _ts_segment(const string &label, int id)
{
    auto text = make_shared<TouchLabel>(label, true, VColour(238, 226, 198, 255),
                                        100);
    auto box = make_shared<Box>(Box::HORZ);
    box->set_main_alignment(Widget::Align::CENTER);
    box->set_cross_alignment(Widget::Align::CENTER);
    box->add_child(std::move(text));
    auto btn = make_shared<MenuButton>();
    btn->set_child(std::move(box));
    btn->touch_card = true;
    btn->touch_ignore_focus = true;
    btn->touch_flex_width = true;
    btn->id = id;
    return btn;
}

static shared_ptr<Widget> _ts_segments(const string &label,
                                       const vector<pair<string, int>> &opts)
{
    auto box = make_shared<Box>(Box::VERT);
    box->set_cross_alignment(Widget::Align::STRETCH);
    box->add_child(make_shared<TouchLabel>(label, true, touch_gold, 80));
    auto row = make_shared<OuterMenu>(false, opts.size(), 1);
    for (size_t i = 0; i < opts.size(); ++i)
    {
        auto b = _ts_segment(opts[i].first, opts[i].second);
        _ts->segs.push_back(b.get());
        row->add_button(std::move(b), i, 0);
    }
    box->add_child(std::move(row));
    return box;
}

static shared_ptr<Widget> _ts_build()
{
    touch_skills &ts = *_ts;
    ts.cards.clear();
    ts.segs.clear();
    const int pad = touch_card_pad();

    auto root = make_shared<Box>(Box::VERT);
    root->set_cross_alignment(Widget::Align::STRETCH);

    string who = you.your_name + " the " + species::name(you.species) + " "
                 + get_job_name(you.char_class);
    auto head = touch_screen_title("Skills", who);
    head->flex_grow = 0;
    root->add_child(head);

    if (!touch_skills::gnoll() && !touch_skills::simple())
    {
        auto seg_row2 = make_shared<Box>(Box::HORZ);
        seg_row2->set_main_alignment(Widget::Align::STRETCH);
        auto a = _ts_segments("TRAINING", { { "Auto", TS_MODE_AUTO },
                                            { "Manual", TS_MODE_MANUAL } });
        a->set_margin_for_sdl(0, pad, 0, 0);
        seg_row2->add_child(std::move(a));
        seg_row2->add_child(_ts_segments("LIST", { { "Useful", TS_SHOW_USEFUL },
                                                   { "All", TS_SHOW_ALL } }));
        seg_row2->set_margin_for_sdl(0, 0, 0, 0);
        seg_row2->flex_grow = 0;
        root->add_child(seg_row2);
    }

    auto status = make_shared<TouchLabel>("", false, touch_dim, 95);
    status->set_margin_for_sdl(pad / 2, 0, pad / 2, pad / 2);
    status->flex_grow = 0;
    ts.status = status.get();
    root->add_child(status);

    // the shown skills, in the game's order, a heading per group
    skill_set shown = _shown_skills(touch_skills::show_all() ? SKM_SHOW_ALL
                                                             : SKM_SHOW_DEFAULT);
    auto list = make_shared<OuterMenu>(true, 1, ARRAYSZ(skill_display_order) * 2);
    int row = 0, group = 0;
    bool group_started = false;
    for (const skill_type sk : skill_display_order)
    {
        if (sk == SK_BLANK_LINE || sk == SK_COLUMN_BREAK)
        {
            if (group_started)
                ++group;
            group_started = false;
            continue;
        }
        if (sk == SK_TITLE || is_invalid_skill(sk) || !shown.count(sk))
            continue;
        if (!group_started)
        {
            auto h = make_shared<TouchLabel>(_ts_group_name(group), true,
                                             touch_gold, 100);
            h->set_margin_for_sdl(row ? pad * 2 : pad / 2, 0, pad / 2, pad / 2);
            list->touch_add_widget(std::move(h), 0, row++);
            group_started = true;
        }

        ts_card c;
        c.sk = sk;
        auto icon = make_shared<Image>(tile_def(tileidx_skill(sk, TRAINING_ENABLED)));
        icon->touch_scale = touch_card_tile_scale();
        icon->flex_grow = 0;
        icon->set_margin_for_sdl(0, pad, 0, 0);
        c.icon = icon.get();

        auto name = make_shared<Text>(formatted_string(skill_name(sk), WHITE));
        if (FontWrapper *f = touch_card_font(true))
            name->set_font(f);
        name->set_margin_for_sdl(0, pad, 0, 0);
        c.name = name.get();
        auto level = make_shared<TouchLabel>("", true, touch_gold, 150);
        level->no_shrink = true;
        c.level = level.get();

        auto line2 = make_shared<TouchLabel>("", false, touch_dim, 90);
        c.line2 = line2.get();
        auto line3 = make_shared<TouchLabel>("", false, touch_dim, 90);
        line3->no_shrink = true;
        c.line3 = line3.get();
        auto target = make_shared<TouchLabel>("", false, _ts_green, 90);
        target->no_shrink = true;
        c.target = target.get();
        auto row3 = make_shared<Box>(Box::HORZ);
        row3->add_child(std::move(line3));
        row3->add_child(std::move(target));
        auto bar = make_shared<TouchSkillBar>();
        bar->set_margin_for_sdl(pad / 2, 0, 0, 0);
        c.bar = bar.get();

        auto col = make_shared<Box>(Box::VERT);
        col->set_cross_alignment(Widget::Align::STRETCH);
        col->add_child(std::move(name));
        col->add_child(std::move(line2));
        col->add_child(std::move(row3));
        col->add_child(std::move(bar));

        // the right side: level over the badge
        auto badge = make_shared<TouchSkillBadge>();
        c.badge = badge.get();
        auto right = make_shared<Box>(Box::VERT);
        right->set_cross_alignment(Widget::Align::CENTER);
        right->add_child(std::move(level));
        right->add_child(std::move(badge));
        right->flex_grow = 0;
        right->set_margin_for_sdl(0, 0, 0, pad);

        auto hbox = make_shared<Box>(Box::HORZ);
        hbox->set_cross_alignment(Widget::Align::CENTER);
        hbox->set_main_alignment(Widget::Align::STRETCH);
        hbox->add_child(std::move(icon));
        hbox->add_child(std::move(col));
        hbox->add_child(std::move(right));
        hbox->set_margin_for_sdl(pad, pad + 2, pad, pad + 2);

        auto btn = make_shared<MenuButton>();
        btn->set_child(std::move(hbox));
        btn->touch_card = true;
        btn->touch_ignore_focus = true;
        btn->id = sk;
        c.btn = btn.get();
        // a long press arrives as the right button: read about the skill
        btn->on_mousedown_event([sk](const MouseEvent& ev) {
            if (ev.button() != MouseEvent::Button::Right)
                return false;
            _ts->describe = sk;
            return true;
        });
        ts.cards.push_back(c);
        list->add_button(std::move(btn), 0, row++);
    }
    root->add_child(list);

    root->on_activate_event([](const ActivateEvent& event) {
        touch_skills &t = *_ts;
        const int id = static_pointer_cast<const MenuButton>(event.target())->id;
        t.message.clear();
        switch (id)
        {
        case TS_VIEW_TRAINING:
        case TS_VIEW_COST:
        case TS_VIEW_TARGETS:
            you.skill_menu_view = id == TS_VIEW_COST ? SKM_VIEW_COST
                                : id == TS_VIEW_TARGETS ? SKM_VIEW_TARGETS
                                                        : SKM_VIEW_TRAINING;
            break;
        case TS_MODE_AUTO:
        case TS_MODE_MANUAL:
            if (you.auto_training != (id == TS_MODE_AUTO))
            {
                // as the game's own switch (SkillMenu::toggle)
                you.auto_training = !you.auto_training;
                Options.default_manual_training = !you.auto_training;
                Options.prefs_dirty = true;
                FixedVector<training_status, NUM_SKILLS> tmp = you.train;
                you.train = you.train_alt;
                you.train_alt = tmp;
                reset_training();
            }
            break;
        case TS_SHOW_USEFUL:
        case TS_SHOW_ALL:
            if (touch_skills::show_all() != (id == TS_SHOW_ALL))
            {
                _touch_show_state = id == TS_SHOW_ALL ? SKM_SHOW_ALL
                                                      : SKM_SHOW_DEFAULT;
                t.rebuild = true;
            }
            break;
        default:
        {
            const skill_type sk = skill_type(id);
            if (is_invalid_skill(sk))
                break;
            if (t.target_mode)
            {
                t.target = sk;
                break;
            }
            if (!touch_skills::can_toggle(sk))
            {
                // nothing to switch: say why (hold still reads about it)
                t.message = touch_skills::why_not(sk);
                break;
            }
            // off -> train -> focus (train / off with focus switched off)
            const int n = Options.skill_focus == SKM_FOCUS_OFF
                          || touch_skills::simple() ? 2 : NUM_TRAINING_STATUSES;
            set_training_status(sk, (training_status)((you.train[sk] + 1) % n));
            reset_training();
            break;
        }
        }
        _ts_refresh();
        _ts_bar();
        return true;
    });
    _ts_refresh();
    return root;
}

// The target sheet: a number (pad or quick buttons), Set / No target.
static void _ts_set_target(skill_type sk)
{
    const bool base = _ts_target_base(sk);
    const int old = you.get_training_target(sk, base);
    string num = old ? _format_skill_target(old) : "";
    bool done = false;
    int result = -1; // -1 cancel, else the target * 10
    string error;

    auto box = make_shared<Box>(Box::VERT);
    box->set_cross_alignment(Widget::Align::STRETCH);
    box->add_child(touch_screen_title(string(skill_name(sk)) + " target",
        make_stringf("Now level %.1f \u00b7 it stops training when it gets"
                     " there", you.skill(sk, 10) / 10.0)));
    box->add_child(make_shared<TouchLabel>("TRAIN UP TO LEVEL", true,
                                           touch_gold, 80));
    auto field = make_shared<Text>();
    if (FontWrapper *f = touch_card_font(true, 170))
        field->set_font(f);
    const int pad = touch_card_pad();
    field->set_margin_for_sdl(pad, pad * 2);
    auto field_card = make_shared<TouchCardBox>();
    field_card->gold = true;
    field_card->set_child(field);
    box->add_child(field_card);
    auto err = make_shared<TouchLabel>("", false, _ts_magenta, 90);
    box->add_child(err);

    auto chips = make_shared<OuterMenu>(false, 5, 1);
    const int quick[] = { 5, 8, 10, 15, 27 };
    for (int i = 0; i < 5; ++i)
        chips->add_button(_ts_segment(to_string(quick[i]), quick[i]), i, 0);
    box->add_child(chips);
    auto acts = make_shared<OuterMenu>(false, 3, 1);
    acts->add_button(_ts_segment("Cancel", -10), 0, 0);
    acts->add_button(_ts_segment("No target", -11), 1, 0);
    auto set = _ts_segment("Set", -12);
    set->touch_chosen = true;
    acts->add_button(std::move(set), 2, 0);
    acts->set_margin_for_sdl(pad, 0, 0, 0);
    box->add_child(acts);

    auto show = [&]() {
        field->set_text(formatted_string(num.empty() ? "0" : num, WHITE));
        err->set_text(error);
    };
    auto accept = [&]() {
        const int v = num.empty() ? 0 : (int)round(atof(num.c_str()) * 10.0);
        if (v > 270)
        {
            error = "Your training target must be 27 or below!";
            show();
            return;
        }
        result = v;
        done = true;
    };
    box->on_activate_event([&](const ActivateEvent& event) {
        const int id = static_pointer_cast<const MenuButton>(event.target())->id;
        if (id == -10)
            done = true;
        else if (id == -11)
        {
            result = 0;
            done = true;
        }
        else if (id == -12)
            accept();
        else
        {
            num = to_string(id);
            error.clear();
            show();
        }
        return true;
    });
    auto popup = make_shared<ui::Popup>(box);
    popup->touch_full_width = true;
    popup->on_hotkey_event([&](const KeyEvent& ev) {
        const int key = ev.key();
        if (ui::key_exits_popup(key, false))
            return done = true;
        if (key == CK_ENTER)
        {
            accept();
            return true;
        }
        if (key == CK_BKSP)
        {
            if (!num.empty())
                num.pop_back();
        }
        else if (isadigit(key) || key == '.' || key == ',')
        {
            if (num.size() < 4)
                num += key == ',' ? '.' : (char)key;
        }
        else
            return false;
        error.clear();
        show();
        return true;
    });
    show();
    touch_number_input pad_keys(true);
    touch_choice_popup bar("", { "Set" }, { "\r" }, "Cancel", "\x1b", true);
    ui::run_layout(std::move(popup), done);
    if (result >= 0)
        you.set_training_target(sk, result, false, base);
}

// Hold a skill: its description in a popup over the skills screen
static void _ts_describe(skill_type sk)
{
    string details;
    string desc = trimmed_string(get_skill_description(sk, false, &details));
    const int pad = touch_card_pad();
    bool done = false, show_details = false;

    auto box = make_shared<Box>(Box::VERT);
    box->set_cross_alignment(Widget::Align::STRETCH);

    // icon, name, level / aptitude / state
    const bool mastered = you.skills[sk] >= MAX_SKILL_LEVEL;
    const int apt = species_apt(sk, you.species);
    string sub = mastered ? "Level 27 (mastered)"
                          : make_stringf("Level %.1f", you.skill(sk, 10) / 10.0);
    sub += make_stringf(" \u00b7 Aptitude %s%d", apt > 0 ? "+" : "", apt);
    if (!touch_skills::gnoll() && !mastered)
    {
        sub += you.train[sk] == TRAINING_FOCUSED ? " \u00b7 Focused"
             : you.train[sk] ? " \u00b7 Training" : " \u00b7 Off";
    }
    auto head = make_shared<Box>(Box::HORZ);
    head->set_cross_alignment(Widget::Align::CENTER);
    auto icon = make_shared<Image>(tile_def(tileidx_skill(sk, TRAINING_ENABLED)));
    icon->touch_scale = touch_card_tile_scale() * 1.3f;
    icon->set_margin_for_sdl(0, pad * 2, 0, 0);
    icon->flex_grow = 0;
    head->add_child(std::move(icon));
    auto names = make_shared<Box>(Box::VERT);
    names->add_child(make_shared<TouchLabel>(skill_name(sk), true, touch_gold,
                                             170));
    names->add_child(make_shared<TouchLabel>(sub, false, touch_dim, 100));
    head->add_child(std::move(names));
    head->set_margin_for_sdl(0, 0, pad * 2, 0);
    box->add_child(std::move(head));

    // the game's description (and the spell failure details, '!')
    auto text = make_shared<Text>();
    if (FontWrapper *f = touch_card_font(false, 115))
        text->set_font(f);
    text->set_wrap_text(true);
    auto set_text = [&]() {
        string t = desc;
        if (show_details && !details.empty())
            t += "\n\n" + trimmed_string(details);
        text->set_text(formatted_string::parse_string(t));
    };
    set_text();
    auto scroller = make_shared<Scroller>();
    scroller->set_child(text);
    box->add_child(scroller);

    if (touch_skills::can_toggle(sk))
    {
        auto states = make_shared<Box>(Box::VERT);
        states->add_child(make_shared<TouchLabel>("Training states", true,
                                                  touch_gold, 100));
        states->add_child(make_shared<TouchLabel>(
            "OFF: gets no experience\n"
            "TRAIN: gets a share of your experience\n"
            "FOCUS: gets twice the share", false,
            VColour(238, 226, 198, 255), 100));
        states->set_margin_for_sdl(pad);
        auto card = make_shared<TouchCardBox>();
        card->set_child(std::move(states));
        card->set_margin_for_sdl(pad * 2, 0, 0, 0);
        card->flex_grow = 0;
        box->add_child(std::move(card));
    }

    auto popup = make_shared<ui::Popup>(box);
    popup->touch_overlay = true;
    popup->on_hotkey_event([&](const KeyEvent& ev) {
        const int key = ev.key();
        if (key == '!' && !details.empty())
        {
            show_details = !show_details;
            set_text();
            return true;
        }
        if (ui::key_exits_popup(key, false) || key == CK_ENTER || key == ' ')
            return done = true;
        return false;
    });
    vector<string> labels, sends;
    if (!details.empty())
    {
        labels.push_back("Spell failure details");
        sends.push_back("!");
    }
    touch_choice_popup bar("", labels, sends, "Close", "\x1b", true);
    ui::run_layout(std::move(popup), done);
}

static void _touch_skills_screen()
{
    touch_skills ts;
    unwind_var<touch_skills *> cur(_ts, &ts);
    // a skill must be on when you leave (SkillMenu::do_skill_enabled_check)
    while (!ts.done && !crawl_state.seen_hups)
    {
        ts.rebuild = false;
        auto popup = make_shared<ui::Popup>(_ts_build());
        popup->touch_full_width = true;
        popup->on_hotkey_event([](const KeyEvent& ev) {
            touch_skills &t = *_ts;
            const int key = ev.key();
            t.message.clear();
            if (key == '=' && !touch_skills::gnoll())
            {
                t.target_mode = !t.target_mode;
            }
            else if (key == '-')
                you.clear_all_training_targets();
            else if (key == '?')
                t.help = true;
            else if (ui::key_exits_popup(key, false))
            {
                if (t.target_mode)
                    t.target_mode = false;
                else if (!skills_being_trained() && trainable_skills())
                    t.message = "You need to turn on at least one skill.";
                else
                    t.done = true;
            }
            else
                return false;
            _ts_refresh();
            _ts_bar();
            return true;
        });
        ui::push_layout(std::move(popup));
        _ts_bar();
        while (!ts.done && !ts.rebuild && !crawl_state.seen_hups)
        {
            ui::pump_events();
            // things that open their own screen, done here and not inside
            // the tap that asked (that would rebuild the rows under it)
            if (ts.describe != SK_NONE)
            {
                const skill_type sk = ts.describe;
                ts.describe = SK_NONE;
                _ts_describe(sk);
                _ts_bar();
            }
            if (ts.target != SK_NONE)
            {
                const skill_type sk = ts.target;
                ts.target = SK_NONE;
                ts.target_mode = false;
                _ts_set_target(sk);
                _ts_refresh();
                _ts_bar();
            }
            if (ts.help)
            {
                ts.help = false;
                {
                    touch_choice_popup bar("", {}, {}, "Close", "\x1b", true);
                    show_skill_menu_help();
                }
                _ts_bar();
            }
        }
        ui::pop_layout();
    }
    jni_choice_popup_hide();
}
#endif

void skill_menu(int flag)
{
    if (flag & SKMF_EXPERIENCE && !trainable_skills())
    {
        mpr("You feel omnipotent.");
        return;
    }

    unwind_bool xp_gain(crawl_state.simulating_xp_gain, flag & SKMF_EXPERIENCE);

    // notify the player again
    you.received_noskill_warning = false;

#if defined(__ANDROID__) && defined(USE_TILE_LOCAL)
    // Touch UI: the card screen (the potion of experience keeps the
    // game's own one)
    if (!(flag & SKMF_EXPERIENCE))
    {
        _touch_skills_screen();
        return;
    }
#endif

#ifdef __ANDROID__
    // Touch UI: the skill screen needs ~56 characters across (one column);
    // with a big text size that is wider than a phone. Use a font that
    // fits while it is open (like the manual), and put the player's back.
    struct crt_font_restore
    {
        FontWrapper *old;
        ~crt_font_restore() { tiles.touch_swap_crt_font(old); }
    } font_restore { tiles.touch_swap_crt_font(tiles.touch_fit_crt_font(
        _one_column ? 56 : 90, tiles.touch_window_width() - 70)) };
#endif
    bool done = false;
    auto skill_menu_ui = make_shared<UISkillMenu>(flag);
    auto popup = make_shared<ui::Popup>(skill_menu_ui);

    skill_menu_ui->on_keydown_event([&done, &skill_menu_ui](const KeyEvent& ev) {
        const auto keyn = numpad_to_regular(ev.key(), true);
#ifdef __ANDROID__
        // the button labels follow the switches after every key
        struct bar_refresh { ~bar_refresh() { _touch_skill_bar(); } } refresh;
#endif

        skill_menu_ui->_expose();

        if (!skm.process_key(keyn))
        {
            switch (keyn)
            {
            case CK_UP:
            case CK_DOWN:
            case CK_LEFT:
            case CK_RIGHT:
                return true;
            case CK_ENTER:
                if (!skm.is_set(SKMF_EXPERIENCE))
                    return true;
            // Fallthrough. In experience mode, you can exit with enter.
            case CK_ESCAPE:
                // Escape cancels help if it is being displayed.
                if (skm.is_set(SKMF_HELP))
                {
                    skm.cancel_help();
                    return true;
                }
                else if (skm.is_set(SKMF_SET_TARGET))
                {
                    skm.cancel_set_target();
                    return true;
                }
            // Fallthrough
            default:
                if (ui::key_exits_popup(keyn, true) && skm.exit())
                    return done = true;
                // Don't exit from !experience on random keys.
                if (!skm.is_set(SKMF_EXPERIENCE) && skm.exit())
                    return done = true;
            }
        }
        else
        {
            vector<MenuItem*> selection = skm.get_selected_items();
            skm.clear_selections();
            // There should only be one selection, otherwise something broke
            if (selection.size() != 1)
                return true;
            int sel_id = selection.at(0)->get_id();
            if (sel_id == SKM_HELP)
                skm.help();
            else if (sel_id == SKM_CLEAR_TARGETS)
                skm.clear_targets();
            else if (sel_id == SKM_SET_TARGET)
                skm.set_target_mode();
            else if (sel_id < 0)
            {
                if (sel_id <= SKM_SWITCH_FIRST)
                    skm.toggle((skill_menu_switch)sel_id);
                else
                    dprf("Unhandled menu switch %d", sel_id);
            }
            else
            {
                skill_type sk = static_cast<skill_type>(sel_id);
                ASSERT(!is_invalid_skill(sk));
                skm.select(sk, keyn);
                skill_menu_ui->_expose();
            }
        }

        return true;
    });

#ifdef USE_TILE_WEB
    // Control this ourself rather than use tiles_crt_popup because we need to
    // tear it down before apply a potion of experience.
    tiles.push_crt_menu("skills");
#endif
    // XXX: this is, in theory, an arbitrary initial height. In practice,
    // there's a bug where an item in the MenuFreeform stays at its original
    // position even after skm.init is called again, crashing when the screen
    // size is actually too small; ideally, the skill menu will get rewritten
    // to use the new ui framework; until then, this fixes the crash.
    skm.init(flag, MIN_LINES);

    // Calling a user lua function here to let players automatically accept
    // the given skill distribution for a potion of experience.
    const bool skip_menu = skm.is_set(SKMF_EXPERIENCE)
        && clua.callbooleanfn(false, "auto_experience", nullptr)
        && skm.exit();

#ifdef __ANDROID__
    unique_ptr<touch_choice_popup> touch_bar;
    if (!skip_menu)
    {
        touch_bar = make_unique<touch_choice_popup>("", vector<string>{},
                                vector<string>{}, "Close", "\x1b", true);
        _touch_skill_bar();
    }
#endif
    if (!skip_menu)
        ui::run_layout(std::move(popup), done);

#ifdef USE_TILE_WEB
    // Tear down the menu before applying experience, to stop force mores while
    // applying experience causing weird issues.
    tiles.pop_menu();
#endif

    if (!crawl_state.seen_hups)
        skm.finish_experience(true);
    skm.clear();
}
