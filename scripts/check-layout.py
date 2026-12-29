#!/usr/bin/env python3
"""Check local Android resource references and the browser layout contract without an SDK."""

from pathlib import Path
import re
import xml.etree.ElementTree as ET

MAIN = Path(__file__).resolve().parents[1] / "app-project/app/src/main"
RES = MAIN / "res"
ANDROID = "{http://schemas.android.com/apk/res/android}"
REFERENCE = re.compile(r"@(?:\+)?(\w+)/([\w.]+)|(?<![.\w])R\.(\w+)\.(\w+)")


def resources():
    definitions = set()
    references = {}
    files = [*MAIN.rglob("*.xml"), *MAIN.rglob("*.java")]
    for file in files:
        text = file.read_text(encoding="utf-8")
        if file.suffix == ".xml":
            root = ET.fromstring(text)
            folder = file.parent.name.split("-")[0]
            if folder == "values":
                for node in root:
                    kind = "array" if node.tag.endswith("-array") else node.tag
                    definitions.add((kind, node.get("name").replace(".", "_")))
            elif file.parent.parent == RES:
                definitions.add((folder, file.stem))
            definitions.update(("id", key) for key in re.findall(r"@\+id/(\w+)", text))
        for xml_kind, xml_name, java_kind, java_name in REFERENCE.findall(text):
            key = (xml_kind or java_kind, (xml_name or java_name).replace(".", "_"))
            references.setdefault(key, file.relative_to(MAIN))

    missing = sorted(references.keys() - definitions)
    if missing:
        raise SystemExit("\n".join(f"{references[key]}: missing {'/'.join(key)}" for key in missing))
    print(f"Resolved {len(references)} app resource references across {len(files)} files.")


def layout(name):
    tree = ET.parse(RES / "layout" / f"{name}.xml")
    return {view.get(ANDROID + "id"): view for view in tree.iter()}


def check_browser():
    panes = layout("main")["@+id/browser_panes"]
    for key in ("pane_a", "pane_b"):
        pane = panes.find(f"*[@{ANDROID}id='@+id/{key}']")
        assert pane is not None and pane.get(ANDROID + "layout_weight") == "1"
    assert panes.get(ANDROID + "orientation") == "horizontal"
    assert [child.get(ANDROID + "id") for child in panes] == [
        "@+id/pane_a", "@+id/pane_divider", "@+id/pane_b"
    ]
    for pane in [panes[0], panes[2]]:
        assert pane.get(ANDROID + "layout_width") == "0dp"
        assert pane.get(ANDROID + "layout_weight") == "1"
        assert pane.get(ANDROID + "layout_height") == "match_parent"
        assert pane.get(ANDROID + "visibility", "visible") == "visible"
    assert panes[1].get(ANDROID + "layout_width") == "@dimen/pane_divider_size"
    assert panes[1].get(ANDROID + "layout_height") == "match_parent"
    flags = ET.parse(RES / "values/bools.xml")
    assert flags.find("bool[@name='dual_pane_default']").text == "true"
    assert len(list(RES.glob("values*/bools.xml"))) == 1
    activity = (MAIN / "java/io/librefiles/app/MainActivity.java").read_text()
    assert "arrangePanes" not in activity and "setOrientation" not in activity
    assert "Prefs.setDualPane(this, !Prefs.dualPane(this))" in activity
    assert "paneB.setVisibility(dual ? View.VISIBLE : View.GONE)" in activity
    assert "divider.setVisibility(dual ? View.VISIBLE : View.GONE)" in activity
    assert "focusPane(dual && activePane == paneB ? paneB : paneA)" in activity
    for file in MAIN.rglob("*.java"):
        assert "panes_horizontal" not in file.read_text()

    for name in ("item_file_row", "item_file_grid"):
        views = layout(name)
        assert views["@+id/row_tile"].tag == "ImageView"
        assert views["@+id/row_check"].get(ANDROID + "src") == "@drawable/ic_checked"
        assert views["@+id/row_name"].tag == views["@+id/row_meta"].tag == "TextView"

    sizes = ET.parse(RES / "values/dimens.xml")
    for token in ("touch_target", "file_row_height"):
        assert int(sizes.find(f"dimen[@name='{token}']").text[:-2]) >= 48
    print("Browser layout checks passed: pane weights, horizontal layout, toggle, row bindings and touch sizes.")


if __name__ == "__main__":
    resources()
    check_browser()
