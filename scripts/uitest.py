"""
Drives Hihu on a device over adb and checks what a person would check by hand: the screens open,
the buttons are where they should be, and the main flows do what they say. It reads the screen
through uiautomator, so it needs Hihu in English, and it never taps a heart or "Download all".

Run it against the emulator by default:

    python -I scripts/uitest.py                    # every test that leaves the queue alone
    python -I scripts/uitest.py --queue            # also the player tests, which play a long mix
    python -I scripts/uitest.py playlists sort     # only these tests
    python -I scripts/uitest.py --list

A phone needs --device <serial>. The player tests replace the queue, so on any device they run
only with --queue, and never while Hihu is playing there. What the script cannot judge, like how
a fade sounds or whether a layout looks right, stays a manual check; it saves screenshots of the
screens it passes through to --shots for that.
"""

import argparse
import html
import os
import re
import subprocess
import sys
import time

PACKAGE = "app.hihu"
# The names of what the tests create start with this, so a run left half way can be cleaned up.
PREFIX = "UiTest"
LONG_MIX_QUERY = "lofi hip hop mix 1 hour"
LONG_MIX_TITLE = r"relax/study to \(Part 1\)"


class Fail(Exception):
    """A check that did not hold; the test stops there."""


class Device:
    """One device over adb: reading its screen, and tapping and typing on it."""

    def __init__(self, serial, shots):
        self.serial = serial
        self.shots = shots
        self.width, self.height = self._size()

    def adb(self, *args, check=True):
        out = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True)
        if check and out.returncode != 0:
            raise Fail("adb %s: %s" % (" ".join(args[:3]), out.stderr.decode("utf-8", "replace").strip()))
        return out.stdout.decode("utf-8", "replace")

    def shell(self, command):
        return self.adb("shell", command)

    def _size(self):
        m = re.search(r"(\d+)x(\d+)", self.shell("wm size").splitlines()[-1])
        return int(m.group(1)), int(m.group(2))

    def nodes(self):
        """Every node on screen with a text or a description, as (label, x, y) at its centre."""
        self.shell("uiautomator dump /sdcard/hihu-ui.xml >/dev/null")
        xml = self.shell("cat /sdcard/hihu-ui.xml")
        found = []
        for node in re.findall(r"<node [^>]*>", xml):
            bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
            if not bounds:
                continue
            x1, y1, x2, y2 = map(int, bounds.groups())
            for attr in ("text", "content-desc"):
                m = re.search(attr + r'="([^"]*)"', node)
                if m and m.group(1):
                    found.append((html.unescape(m.group(1)), (x1 + x2) // 2, (y1 + y2) // 2))
        return found

    def find(self, pattern, nodes=None):
        """The nodes whose label matches [pattern] (a regex, searched), top to bottom."""
        want = re.compile(pattern)
        hits = [n for n in (nodes if nodes is not None else self.nodes()) if want.search(n[0]) and n[2] > 0]
        return sorted(hits, key=lambda n: (n[2], n[1]))

    def wait(self, pattern, timeout=10.0):
        """The first node matching [pattern], waiting for it to show up to [timeout] seconds."""
        end = time.time() + timeout
        while True:
            hits = self.find(pattern)
            if hits:
                return hits[0]
            if time.time() > end:
                raise Fail("never showed: %s" % pattern)
            time.sleep(0.5)

    def gone(self, pattern, timeout=8.0):
        end = time.time() + timeout
        while self.find(pattern):
            if time.time() > end:
                raise Fail("still shows: %s" % pattern)
            time.sleep(0.5)

    def tap(self, target, timeout=10.0):
        """Taps [target]: a node, or a pattern waited for."""
        node = target if isinstance(target, tuple) else self.wait(target, timeout)
        self.shell("input tap %d %d" % (node[1], node[2]))
        time.sleep(0.8)
        return node

    def hold(self, target):
        node = target if isinstance(target, tuple) else self.wait(target)
        self.shell("input swipe %d %d %d %d 1200" % (node[1], node[2], node[1], node[2]))
        time.sleep(1.0)

    def type(self, text):
        self.shell("input text %s" % text.replace(" ", "%s"))
        time.sleep(0.5)

    def key(self, code):
        self.shell("input keyevent %s" % code)
        time.sleep(0.8)

    def scroll(self, up=False):
        x, top, bottom = self.width // 2, self.height * 2 // 5, self.height * 3 // 4
        a, b = (top, bottom) if up else (bottom, top)
        self.shell("input swipe %d %d %d %d 300" % (x, a, x, b))
        time.sleep(0.7)

    def scroll_to(self, pattern, tries=10):
        """
        Scrolls until [pattern] shows above the mini player, and returns it: down first, then up,
        since a list may have been left scrolled past it.
        """
        for up in (False, True):
            for _ in range(tries):
                hits = [n for n in self.find(pattern) if self.height // 10 < n[2] < self.height * 3 // 4]
                if hits:
                    return hits[0]
                self.scroll(up)
        raise Fail("not found while scrolling: %s" % pattern)

    def top(self, pattern):
        """The topmost node matching [pattern], as the buttons along the top of a page."""
        hits = self.find(pattern)
        if not hits:
            raise Fail("no %s on screen" % pattern)
        return hits[0]

    def shot(self, name):
        if not self.shots:
            return
        os.makedirs(self.shots, exist_ok=True)
        data = subprocess.run(["adb", "-s", self.serial, "exec-out", "screencap", "-p"], capture_output=True).stdout
        with open(os.path.join(self.shots, name + ".png"), "wb") as f:
            f.write(data)

    def foreground(self):
        return PACKAGE + "/" in self.shell("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")

    def playing(self):
        session = self.shell("dumpsys media_session")
        part = session[session.find("package=" + PACKAGE):][:4000] if ("package=" + PACKAGE) in session else ""
        # Newer Android writes the state by name, Android 10 by number (3 is playing).
        return re.search(r"state=(PLAYING|3)\b", part) is not None

    def position_ms(self):
        """The position under the player's seek bar, as m:ss or h:mm:ss, in milliseconds."""
        times = [n for n in self.find(r"^\d+:\d\d(:\d\d)?$") if n[1] < self.width // 2]
        if not times:
            raise Fail("no position under the seek bar")
        return to_ms(times[0][0])


def to_ms(text):
    total = 0
    for part in text.split(":"):
        total = total * 60 + int(part)
    return total * 1000


def check(ok, message):
    if not ok:
        raise Fail(message)


# The tests. Each starts from Hihu open on a tab and leaves what it made deleted.

def home(d):
    """Back to Hihu's Library tab, from wherever the last test left it."""
    if not d.foreground():
        d.shell("monkey -p %s -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1" % PACKAGE)
        time.sleep(4)
    for _ in range(4):
        if d.find(r"^Library$") and d.find(r"^Home$"):
            break
        d.key(4)
        if not d.foreground():
            d.shell("monkey -p %s -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1" % PACKAGE)
            time.sleep(4)
    d.tap(r"^Library$")
    time.sleep(1)


def open_settings(d):
    home(d)
    d.tap(d.top(r"^Settings$"))
    d.wait(r"^Appearance$")


def test_launch(d):
    """Hihu opens on its tabs, in English, and comes back to the front after Home."""
    home(d)
    for tab in ("Home", "Search", "Explore", "Library"):
        d.wait("^%s$" % tab)
    d.key(3)
    d.shell("monkey -p %s -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1" % PACKAGE)
    time.sleep(3)
    check(d.foreground(), "Hihu did not come back to the front")
    d.shot("launch")


def test_settings(d):
    """The Settings groups come in their order, each with the switches that belong to it."""
    open_settings(d)
    groups = ["YouTube Music", "Appearance", "Streaming", "Sound", "Playback", "Player buttons", "Lyrics",
              "Library", "Downloads", "About"]
    rows = {
        "Streaming": ["on Wi-Fi", "Keep recent songs"],
        "Sound": ["Skip silence", "Crossfade", "Equalizer"],
        "Player buttons": ["Jump buttons", "Sleep timer button", "Equalizer button"],
        "Lyrics": ["Keep screen on", "Latin letters button", "Timing buttons"],
    }
    seen, labels = [], []
    for _ in range(14):
        nodes = d.nodes()
        labels += [n[0] for n in nodes]
        for n in d.find("^(%s)$" % "|".join(map(re.escape, groups)), nodes):
            if n[0] not in seen:
                seen.append(n[0])
        d.scroll()
    check(seen == groups, "groups out of order: %s" % seen)
    for group, wanted in rows.items():
        for row in wanted:
            check(any(re.search(row, label) for label in labels), "%s has no %s" % (group, row))
    d.key(4)


def make_playlist(d, name):
    home(d)
    d.tap(d.scroll_to(r"^New playlist$"))
    d.type(name)
    d.tap(r"^Create$")
    time.sleep(1)
    home(d)
    d.scroll_to("^%s$" % name)


def delete_playlists_named(d, pattern):
    """Deletes every playlist whose name matches [pattern] from the Library, one by one."""
    for _ in range(10):
        home(d)
        try:
            row = d.scroll_to(pattern, tries=6)
        except Fail:
            return
        menus = [n for n in d.find(r"^More options$") if abs(n[2] - row[2]) < 80]
        check(menus, "no menu on the playlist row %s" % row[0])
        d.tap(menus[0])
        d.tap(r"^Delete playlist$")
        d.tap(r"^Delete$")
        time.sleep(1)


def test_playlists(d):
    """Library: a playlist renamed from its row menu, and several deleted at once by holding one."""
    names = [PREFIX + "One", PREFIX + "Two", PREFIX + "Three"]
    for name in names:
        make_playlist(d, name)
    home(d)
    d.scroll_to("^%s$" % names[0])
    row = d.find("^%s$" % names[0])[0]
    d.tap([n for n in d.find(r"^More options$") if abs(n[2] - row[2]) < 80][0])
    d.tap(r"^Rename$")
    # The old name opens selected, so typing replaces it.
    d.type(PREFIX + "Renamed")
    d.tap(r"^Save$")
    check(d.find("^%sRenamed$" % PREFIX), "the rename did not take, or kept the old name in front")
    names[0] = PREFIX + "Renamed"
    d.shot("playlists-renamed")
    # Hold one, tap the others, delete them together.
    d.hold("^%s$" % re.escape(names[1]))
    d.tap("^%s$" % re.escape(names[2]))
    d.wait(r"^2 selected$")
    d.shot("playlists-selected")
    d.tap(d.top(r"^Delete playlist$"))
    d.wait(r"Delete 2 playlists\?")
    d.tap(d.find(r"^Delete$")[-1])
    d.gone("^%s$" % re.escape(names[1]))
    check(not d.find("^%s$" % re.escape(names[2])), "the second chosen playlist is still there")
    delete_playlists_named(d, "^%s$" % re.escape(names[0]))


def add_from_history(d, playlist, count):
    """Adds the first [count] songs of History to [playlist] through each row's menu; their titles."""
    home(d)
    d.tap(d.scroll_to(r"^History$"))
    d.wait(r"songs?$")
    menus = [n for n in d.find(r"^More options$") if n[2] < d.height * 3 // 4][:count]
    check(len(menus) == count, "History needs %d songs, has %d on screen" % (count, len(menus)))
    titles = []
    for menu in menus:
        d.tap(menu)
        d.tap(r"^Add to playlist$")
        d.tap("^%s$" % playlist)
        time.sleep(1)
    d.key(4)
    return titles


def playlist_order(d):
    """The song titles of the open playlist, top to bottom, as far as the screen shows them."""
    nodes = d.nodes()
    handles = [n[2] for n in d.find(r"^Drag to reorder$", nodes)]
    titles = []
    for y in handles:
        row = [n for n in nodes if abs(n[2] - y) < 60 and n[1] < d.width * 3 // 4 and not re.match(r"^(More options|Drag to reorder)$", n[0])]
        row.sort(key=lambda n: n[2])
        if row:
            titles.append((row[0][0], row[-1][0]))
    return titles


def open_playlist(d, name):
    home(d)
    d.tap(d.scroll_to("^%s$" % name))
    d.wait(r"songs?$")
    d.scroll()


def sort_playlist(d, order):
    d.tap(d.top(r"^More options$"))
    d.tap(r"^Sort songs$")
    d.tap("^%s$" % order)
    time.sleep(1.5)


def test_sort(d):
    """Inside a playlist: sorting by title, by artist and turned around puts the songs in that order."""
    name = PREFIX + "Sort"
    make_playlist(d, name)
    try:
        add_from_history(d, name, 4)
        open_playlist(d, name)
        before = playlist_order(d)
        check(len(before) == 4, "the playlist shows %d songs, not 4" % len(before))
        sort_playlist(d, "Title")
        titles = [t for t, _ in playlist_order(d)]
        check(titles == sorted(titles, key=str.casefold), "not in title order: %s" % titles)
        sort_playlist(d, "Artist")
        artists = [a.split(" · ")[0] for _, a in playlist_order(d)]
        check(artists == sorted(artists, key=str.casefold), "not in artist order: %s" % artists)
        now = playlist_order(d)
        sort_playlist(d, "Reverse the order")
        check(playlist_order(d) == now[::-1], "not turned around")
        d.shot("sorted")
    finally:
        delete_playlists_named(d, "^%s$" % name)


def test_remove(d):
    """Inside a playlist: two songs chosen together leave it at once, and the bar sits below the status bar."""
    name = PREFIX + "Remove"
    make_playlist(d, name)
    try:
        add_from_history(d, name, 3)
        open_playlist(d, name)
        first, second = [t for t, _ in playlist_order(d)][:2]
        d.hold("^%s$" % re.escape(first))
        d.tap("^%s$" % re.escape(second))
        bar = d.wait(r"^2 selected$")
        check(bar[2] > d.height * 0.04, "the selection bar sits under the status bar")
        d.shot("remove-selected")
        d.tap(r"^Remove from playlist$")
        d.wait(r"^1 song$")
    finally:
        delete_playlists_named(d, "^%s$" % name)


def play_long_mix(d):
    home(d)
    d.tap(r"^Search$")
    d.tap(r"^Videos$")
    # The field may still hold the last search: empty it by hand, as Clear can leave it unfocused.
    d.tap(r"^Songs, artists|^lofi")
    d.key("KEYCODE_MOVE_END")
    d.shell("input keyevent " + " ".join(["KEYCODE_DEL"] * 60))
    d.type(LONG_MIX_QUERY)
    d.key(66)
    # A result in the list, not the same title in the mini player below it.
    hits = []
    for _ in range(6):
        time.sleep(2)
        hits = [n for n in d.find(LONG_MIX_TITLE) if d.height // 5 < n[2] < d.height * 2 // 3]
        if hits:
            break
        d.scroll()
    check(hits, "no search result for the mix")
    d.tap(hits[0])
    # The mini player takes the mix once it has loaded.
    deadline = time.time() + 20
    mini = []
    while not mini and time.time() < deadline:
        time.sleep(2)
        mini = [n for n in d.find(r"^lofi hip hop mix") if n[2] > d.height * 2 // 3]
    check(mini, "the mix is not in the mini player")
    d.tap(mini[-1])
    d.wait(r"^Ahead 10 seconds$", timeout=15)
    ensure_playing(d)


def ensure_playing(d):
    """Presses play in the open player when the music is not playing, and waits for it to."""
    if d.playing():
        return
    if d.find(r"^Play$"):
        d.tap(d.find(r"^Play$")[-1])
    deadline = time.time() + 15
    while not d.playing():
        check(time.time() < deadline, "the mix does not play")
        time.sleep(1)


def test_player(d):
    """A long mix: its chapters show and jump, and the jump buttons move 10 seconds each way."""
    play_long_mix(d)
    chapter = d.wait(r"^Chapters, now playing: ", timeout=15)
    d.shot("player")
    start = d.position_ms()
    d.tap(r"^Ahead 10 seconds$")
    ahead = d.position_ms()
    check(8000 <= ahead - start <= 14000, "ahead moved %d ms" % (ahead - start))
    d.tap(r"^Back 10 seconds$")
    back = d.position_ms()
    check(-11000 <= back - ahead <= -7000, "back moved %d ms" % (back - ahead))
    d.tap(chapter)
    d.wait(r"^Chapters$")
    times = [n for n in d.find(r"^\d+:\d\d$") if n[1] < d.width // 4]
    check(len(times) >= 4, "the chapter list shows %d chapters" % len(times))
    d.shot("chapters")
    target = times[3]
    d.tap(target)
    landed = d.position_ms()
    check(0 <= landed - to_ms(target[0]) <= 4000, "the chapter jump landed at %d ms" % landed)


def test_sleep_chapter(d):
    """Sleep at the end of a chapter pauses there. Plays up to a minute of the mix."""
    if not d.find(r"^Chapters, now playing: "):
        play_long_mix(d)
    chapter = d.wait(r"^Chapters, now playing: ")
    d.tap(chapter)
    d.wait(r"^Chapters$")
    times = [n for n in d.find(r"^\d+:\d\d$") if n[1] < d.width // 4]
    d.tap(times[1])
    end = to_ms(times[2][0])
    # Close to the end of that chapter, by jumps of 10 seconds.
    while end - d.position_ms() > 25000:
        d.tap(r"^Ahead 10 seconds$")
    ensure_playing(d)
    d.tap(r"^Sleep timer$")
    d.tap(r"^End of chapter$")
    # Paused once the position holds still; a moment of buffering is not a pause.
    deadline = time.time() + 60
    last, stop = None, d.position_ms()
    while stop != last and time.time() < deadline:
        time.sleep(3)
        last, stop = stop, d.position_ms()
    check(stop == last and not d.playing(), "still playing a minute later")
    check(abs(stop - end) <= 3000, "paused at %d ms, the chapter ends at %d ms" % (stop, end))


TESTS = {
    "launch": (test_launch, False),
    "settings": (test_settings, False),
    "playlists": (test_playlists, False),
    "sort": (test_sort, False),
    "remove": (test_remove, False),
    "player": (test_player, True),
    "sleep": (test_sleep_chapter, True),
}


def default_device():
    lines = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout.splitlines()[1:]
    emulators = [l.split()[0] for l in lines if l.startswith("emulator-") and l.split()[-1] == "device"]
    if not emulators:
        sys.exit("No emulator running. Start one, or name a device with --device.")
    return emulators[0]


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Drives Hihu over adb and checks its flows.")
    parser.add_argument("tests", nargs="*", help="tests to run; all by default")
    parser.add_argument("--device", help="adb serial; the first emulator by default")
    parser.add_argument("--queue", action="store_true", help="also run the tests that replace the queue")
    parser.add_argument("--install", help="an APK to install first")
    parser.add_argument("--shots", help="a folder for screenshots of the screens passed")
    parser.add_argument("--list", action="store_true", help="list the tests and stop")
    args = parser.parse_args()

    if args.list:
        for name, (fn, queue) in TESTS.items():
            print("%-10s %s%s" % (name, fn.__doc__.strip(), "  [--queue]" if queue else ""))
        return
    unknown = [t for t in args.tests if t not in TESTS]
    if unknown:
        sys.exit("Unknown tests: %s" % ", ".join(unknown))

    d = Device(args.device or default_device(), args.shots)
    picked = args.tests or list(TESTS)
    if not args.queue:
        skipped = [t for t in picked if TESTS[t][1]]
        picked = [t for t in picked if not TESTS[t][1]]
        if skipped:
            print("skipped without --queue: %s" % ", ".join(skipped))
    # Music playing on a phone is someone listening; on an emulator it is a test's left over.
    if not d.serial.startswith("emulator-") and d.playing() and (args.install or any(TESTS[t][1] for t in picked)):
        sys.exit("Hihu is playing on %s; pause it first, an install or a queue test would stop it." % d.serial)
    if args.install:
        print(d.adb("install", "-r", args.install).strip().splitlines()[-1])
    d.adb("logcat", "-b", "crash", "-c", check=False)

    failed = []
    for name in picked:
        started = time.time()
        try:
            TESTS[name][0](d)
            print("PASS  %-10s %4.0fs" % (name, time.time() - started))
        except Fail as e:
            failed.append(name)
            d.shot("fail-" + name)
            print("FAIL  %-10s %4.0fs  %s" % (name, time.time() - started, e))
    crashes = d.adb("logcat", "-b", "crash", "-d", check=False)
    if PACKAGE in crashes:
        failed.append("crash")
        print("FAIL  crash      Hihu crashed during the run:\n" + crashes[-3000:])
    # Whatever a failed test left behind goes too.
    if failed:
        try:
            delete_playlists_named(d, "^%s" % PREFIX)
        except Fail:
            pass
    print("%d passed, %d failed" % (len(picked) - len([f for f in failed if f != "crash"]), len(failed)))
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
