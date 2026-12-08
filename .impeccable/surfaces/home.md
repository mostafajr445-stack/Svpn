---
version: 1
slug: "home"
primary_target: "home"
related_targets: ["psiphon","aether","masterdns","lantern"]
---

# Surface brief: home

The app opens here. Status-first: tunnel, core, exit. All nine cards stay reachable — four
shipped cores and five roadmap entries — and nothing already configured per core gets buried.

## Direction contract

**THESIS** — The home screen is a transit network, not a dashboard: the four cores are lines
on a route diagram and a connection is a lit line running to its terminus. It refuses the
category default — one centred power button over a server list — because a visitor in
Tehran reading the screen in sunlight needs to know *which* core is carrying them and *where*
they exit, not to be told the tunnel is simply "on".

**OWN-WORLD** — Tehran Metro wayfinding: vitreous-enamel signage plates and route-diagram
ink. Palette `#0b3d91` (line blue), `#009639` (line green), `#e4002b` (line red), `#f5f5f2`
(enamel ground), `#111827` (signage ink), with `#c9a227` reserved for the active state.
Components read as signage: 4–6dp route strokes with round caps, station dots as ringed
circles, plate labels in tight uppercase-equivalent Persian, tabular figures for latency and
exit IP. With every string removed the screen still reads as a network diagram, not a list.

**STORY** — The visitor arrives and, within one glance, learns which line is lit, rides it by
pressing the interchange control, and reads the exit IP as the terminus. They believe the
state because the diagram and the status say the same thing. They leave having connected
once and knowing where to come back to change cores.

**FIRST VIEWPORT** — Edge-to-edge, top to bottom: (1) a **route band**, ~150dp, full bleed —
one horizontal line with four station dots for Psiphon, Aether, Master DNS and Lantern and a
fifth terminus dot for the exit; the active core's segment is painted in its line colour at
6dp, inactive segments are 2dp `#111827` at 18% and the active dot carries a filled ring;
the exit IP sits under the terminus in tabular figures. (2) Directly beneath, the primary
action: a full-width enamel **interchange plate**, 56dp tall, `#111827` ground with
`#f5f5f2` label, its state word in Persian — this is the connect control, centered on the
same axis as the band so the eye falls from lit line to action without travelling. (3)
Below the fold-line, the nine cards as a **station list**: each row a 24dp station dot on a
2dp vertical rail, the four live cores carrying their line colour and the five roadmap rows
in muted ink, Persian RTL labels, 48dp minimum targets. Signature interaction: on connect
the lit stroke **draws** from the selected core's dot to the terminus, the dot fills, and the
exit IP resolves in place — one directional gesture, never a loop. Motion grammar: strokes
draw and dots fill at 220ms with a standard easing; no fades, bounces or parallax, and
`prefers-reduced-motion` renders the completed state immediately.

**FORM** — Tehran Metro Wayfinding, position 5 on the ordered list, seed:c2e63de695384ec3.

**FINISH** — unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
