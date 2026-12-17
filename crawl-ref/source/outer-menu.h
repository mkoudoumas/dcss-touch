/**
 * @file
 * @brief Menu button used in non-game menus
**/

#pragma once

#include <vector>

#include "ui.h"
#include "tilefont.h"
#include "libconsole.h"

using std::vector;

class MenuButton : public ui::Bin
{
    friend class OuterMenu;
public:
    MenuButton();

    virtual void _render() override;
    virtual ui::SizeReq _get_preferred_size(ui::Widget::Direction, int) override;
    virtual void _allocate_region() override;
    virtual bool on_event(const ui::Event& event) override;

    int id = 0;
    int hotkey = 0;
    colour_t highlight_colour = LIGHTGREY;
#ifndef USE_TILE_LOCAL
    colour_t fg_highlight = BLACK;
#endif
    string description;
#ifdef __ANDROID__
    // Touch UI: keep the row as short as its text (no finger-sized row)
    bool touch_compact = false;
    // Touch UI: drawn as a rounded card (gold border when chosen)
    bool touch_card = false;
    // ... and only as wide as its grid column gives (equal columns)
    bool touch_flex_width = false;
    // a heading over its description (cards)
    string touch_title;
    // drawn gold-bordered while set, whatever has the focus (segments)
    bool touch_chosen = false;
    // the focus does not draw the gold border (skill cards)
    bool touch_ignore_focus = false;
#endif

    bool activate();

#ifdef USE_TILE_WEB
    void serialize();
#endif

protected:
    bool can_take_focus() override { return true; };

    bool focused = false;
    bool hovered = false;
    bool active = false;
#ifdef USE_TILE_LOCAL
    ShapeBuffer m_buf;
    LineBuffer m_line_buf;
#endif

#ifndef USE_TILE_LOCAL
    void recolour_descendants(const shared_ptr<Widget>& node);
    colour_t fg_normal = LIGHTGREY;
#endif
};

class OuterMenu : public ui::Widget
{
public:
    OuterMenu(bool can_shrink, int width, int height);

#ifdef USE_TILE_WEB
    ~OuterMenu();
    void serialize(string name);
    static void recv_outer_menu_focus(const char *menu_id, int hotkey);
#endif

    virtual void _render() override;
    virtual ui::SizeReq _get_preferred_size(ui::Widget::Direction, int) override;
    virtual void _allocate_region() override;
    virtual bool on_event(const ui::Event& event) override;

    virtual shared_ptr<Widget> get_child_at_offset(int, int) override {
        return m_root;
    }

#ifdef __ANDROID__
    // Touch UI: put the columns under each other (call before adding
    // anything), for a screen too narrow for them side by side.
    void touch_stack_columns();
    // Do `cols` columns of `chars` characters (plus an icon) fit the screen?
    static bool touch_columns_fit(int cols, int chars);
    // Height of a finger-sized row (logical px).
    static int touch_row_height();
#endif
#ifdef __ANDROID__
    // Touch UI: any widget (a heading) in the grid, `span` columns wide
    void touch_add_widget(shared_ptr<ui::Widget> w, int x, int y,
                          int span = 1);
    // descriptions in the card font, under a gold heading
    bool touch_cards = false;
#endif
    void add_button(shared_ptr<MenuButton> btn, int x, int y);
    void add_label(shared_ptr<ui::Text> label, int x, int y);
    MenuButton* get_button(int x, int y);
    MenuButton* get_button_by_id(int id);
    const vector<MenuButton*>& get_buttons() { return m_buttons; };
    void set_initial_focus(MenuButton *btn) {
        ASSERT(!have_allocated);
        m_initial_focus = btn;
    };

    void scroll_button_into_view(MenuButton *btn);

    weak_ptr<OuterMenu> linked_menus[4];
    shared_ptr<ui::Switcher> descriptions;
    const char *menu_id {nullptr};

protected:
    bool scroller_event_hook(const ui::Event& ev);
    bool move_button_focus(int fx, int fy, int dx, int dy, int limit);

    shared_ptr<ui::Grid> m_grid;
    shared_ptr<ui::Widget> m_root;
    vector<MenuButton*> m_buttons;
    vector<pair<formatted_string, coord_def>> m_labels;
    vector<int> m_description_indexes;
    int m_width;
    int m_height;
#ifdef __ANDROID__
    int m_touch_col_h = 0; // > 0: columns stacked, this was their height
    void touch_pos(int &x, int &y) const
    {
        if (m_touch_col_h)
        {
            y = x * m_touch_col_h + y;
            x = 0;
        }
    }
#endif
    MenuButton* m_initial_focus {nullptr};

    bool have_allocated {false};

    static bool focus_button_on_mouseenter;
};

#if defined(__ANDROID__) && defined(USE_TILE_LOCAL)
// Touch UI: the card look of the in-game menus, for the start screens.
class FontBuffer;

// The app's font (Alegreya), `pct` percent of the menu font size.
FontWrapper *touch_card_font(bool bold, int pct = 125);
// Picture size on a card (logical px) and its scale from a 32 px tile.
int touch_card_tile();
float touch_card_tile_scale();
// Card colours
extern const VColour touch_gold, touch_dim;

// Text in a true colour (gold headings), wrapped to its width.
class TouchLabel : public ui::Widget
{
public:
    TouchLabel(const string &text, bool bold, VColour col, int pct = 125);
    ~TouchLabel();
    void set_text(const string &text);
    void set_colour(VColour col);
    bool no_shrink = false; // never narrower than its text (numbers)
    void _render() override;
    ui::SizeReq _get_preferred_size(ui::Widget::Direction, int) override;
    void _allocate_region() override;
private:
    vector<string> lines(int width) const;
    string m_text;
    FontWrapper *m_font;
    VColour m_col;
    unique_ptr<FontBuffer> m_buf;
};

// A plain card behind its child (description box, name field).
class TouchCardBox : public ui::Bin
{
public:
    void _render() override;
    ui::SizeReq _get_preferred_size(ui::Widget::Direction, int) override;
    void _allocate_region() override;
    bool gold = false; // gold border
private:
    ShapeBuffer m_buf;
};

// The padding inside a card (logical px)
int touch_card_pad();
// A gold title with a dim line under it, over a whole screen
shared_ptr<ui::Widget> touch_screen_title(const string &title,
                                          const string &sub);
// A tile picture at card size (nullptr for no tile), `mult` times bigger
shared_ptr<ui::Widget> touch_card_picture(tile_def tile, float mult = 1.f);
// A card button: picture (nullptr: an empty space), the name in bold, an
// optional second line (wrapped) in a colour
shared_ptr<MenuButton> touch_card_button(shared_ptr<ui::Widget> picture,
        const string &name, COLOURS name_col, const string &sub,
        VColour sub_col = touch_gold, int name_pct = 125);

// Card drawing shared by the above.
void touch_card_draw(ShapeBuffer &buf, const ui::Region &r, bool chosen,
                     bool pressed);
#endif
