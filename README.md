# Borderless Fullscreen

Real fullscreen for RuneLite: the title bar and window borders disappear and the game fills your whole screen. Press **Alt+Enter** (or the fullscreen button in the RuneLite toolbar) to switch on, and Alt+Enter again to go back.

## Why another fullscreen plugin?

The older Fullscreen plugin rebuilds the whole game window each time you switch, and stops and restarts the GPU plugin to survive that. That's why it comes with a warning that it can break your installation.

This plugin never rebuilds the window. It only:
- collapses RuneLite's own title bar (and the toolbar in it) to zero height
- removes the thin border RuneLite draws around the game
- sizes the window so the game covers the screen exactly

The game, the GPU plugin and other renderers keep running as normal, and everything goes back to how it was when you switch off.

## Settings

| Setting | Default | What it does |
|---|---|---|
| Hotkey | Alt+Enter | Turns fullscreen on and off |
| Remember fullscreen | On | If you close RuneLite in fullscreen, it starts in fullscreen next time |

## Good to know

- Needs **Enable custom window chrome** turned on in the RuneLite settings (Window settings). That's the default on Windows.
- In fullscreen the RuneLite toolbar is hidden. Ctrl+F12 (RuneLite's own hotkey) still opens and closes the last used side panel. To pick another panel, switch fullscreen off for a moment.
- If the screen resolution changes while you're in fullscreen, the window follows automatically.
- Not available on macOS, which has its own fullscreen (the green button).

## License

BSD 2-Clause, see [LICENSE](LICENSE).
