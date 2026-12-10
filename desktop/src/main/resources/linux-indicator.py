"""Run the Ubuntu top-bar indicator and send menu actions to the desktop app."""
import sys

import gi

gi.require_version("Gtk", "3.0")
gi.require_version("AyatanaAppIndicator3", "0.1")
from gi.repository import AyatanaAppIndicator3 as AppIndicator
from gi.repository import Gio, GLib, Gtk


def main(icon):
    ready, _ = Gtk.init_check()
    if not ready:
        return

    session = Gio.bus_get_sync(Gio.BusType.SESSION, None)
    watcher = session.call_sync(
        "org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus",
        "NameHasOwner", GLib.Variant("(s)", ("org.kde.StatusNotifierWatcher",)),
        GLib.VariantType.new("(b)"), Gio.DBusCallFlags.NONE, 1500, None,
    )
    if not watcher.unpack()[0]:
        return

    indicator = AppIndicator.Indicator.new(
        "mcpserved", icon, AppIndicator.IndicatorCategory.APPLICATION_STATUS,
    )
    indicator.set_title("MCPServed")
    menu = Gtk.Menu()
    for label, action in (("Open MCPServed", "open"), ("Quit", "quit")):
        item = Gtk.MenuItem(label=label)
        item.connect("activate", lambda _, value: print(value, flush=True), action)
        menu.append(item)
    menu.show_all()
    indicator.set_menu(menu)
    indicator.set_status(AppIndicator.IndicatorStatus.ACTIVE)
    print("ready", flush=True)

    def parent_closed(*_):
        Gtk.main_quit()
        return False

    GLib.io_add_watch(sys.stdin.fileno(), GLib.IO_HUP | GLib.IO_ERR, parent_closed)
    watch_id = Gio.bus_watch_name_on_connection(
        session, "org.kde.StatusNotifierWatcher", Gio.BusNameWatcherFlags.NONE,
        None, parent_closed,
    )
    try:
        Gtk.main()
    finally:
        Gio.bus_unwatch_name(watch_id)


if __name__ == "__main__":
    main(sys.argv[1])
