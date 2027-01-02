ID = "now"
NAME = "Now Playing"
VERSION = "1.0.0"
AUTHOR = "Rei"
DESCRIPTION = "Insert track info (.now$), insert card image (.now -img$), or send sticker (.now -stk$)."
ENABLED = True
COMMANDS = ["now"]

from dataclasses import dataclass

import sdk
from sdk.errors import PermissionDenied, SdkError

s = sdk.app.session("*")

SIZE = 512
PAD = 32
CONTENT_W = SIZE - PAD * 2


def _fmt_time(ms: int) -> str:
    total = max(0, ms // 1000)
    h, rem = divmod(total, 3600)
    m, sec = divmod(rem, 60)
    return f"{h}:{m:02d}:{sec:02d}" if h else f"{m}:{sec:02d}"


@dataclass(frozen=True)
class Track:
    title: str
    artist: str
    album: str
    app_name: str
    state: str
    position_ms: int
    duration_ms: int
    art_mem_id: str | None
    icon_mem_id: str | None

    @classmethod
    def from_dict(cls, raw: dict) -> "Track":
        return cls(
            title=raw.get("title", ""),
            artist=raw.get("artist", ""),
            album=raw.get("album", ""),
            app_name=raw.get("app_name", ""),
            state=raw.get("state", ""),
            position_ms=raw.get("position_ms", 0),
            duration_ms=raw.get("duration_ms", 0),
            art_mem_id=raw.get("art_mem_id"),
            icon_mem_id=raw.get("icon_mem_id"),
        )

    @property
    def display_title(self) -> str:
        return self.title or "Now Playing"

    @property
    def subtitle(self) -> str:
        return self.artist or self.album

    @property
    def badge(self) -> str | None:
        return self.state.capitalize() if self.state and self.state != "unknown" else None

    @property
    def caption(self) -> str:
        head = f"Now listening to {self.title}" if self.title else "Now playing"
        if self.artist:
            head = f"{head} — {self.artist}"
        return f"🎵 {head}"

    @property
    def temp_ids(self) -> tuple[str, ...]:
        return tuple(mid for mid in (self.art_mem_id, self.icon_mem_id) if mid)

    def _background_layers(self) -> list[dict]:
        layers: list[dict] = []
        if self.art_mem_id:
            layers.append(
                {"type": "image", "mem_id": self.art_mem_id, "x": 0, "y": 0, "w": SIZE, "h": SIZE, "scale": "cover"}
            )
        # Dominant-color dark radial vignette + bottom gradient so white text stays legible.
        layers.append(
            {
                "type": "gradient",
                "direction": "radial",
                "colors": ["dominant_dark:18", "dominant_dark:C8"],
                "stops": [0.25, 1.0],
                "radius_px": 370,
            }
        )
        layers.append(
            {
                "type": "gradient",
                "direction": "bottom",
                "colors": ["dominant_dark:00", "dominant_dark:A8", "dominant_dark:EB"],
                "stops": [0.22, 0.62, 1.0],
            }
        )
        return layers

    def _header_layers(self) -> list[dict]:
        layers: list[dict] = []
        meta_x = PAD
        if self.icon_mem_id:
            layers.append(
                {
                    "type": "image",
                    "mem_id": self.icon_mem_id,
                    "x": PAD,
                    "y": PAD,
                    "w": 28,
                    "h": 28,
                    "radius": 6,
                    "scale": "contain",
                }
            )
            meta_x = PAD + 38
        badge = self.badge
        if self.app_name:
            layers.append(
                {
                    "type": "text",
                    "text": self.app_name,
                    "x": meta_x,
                    "y": PAD + 2,
                    "max_w": SIZE - PAD - meta_x - (110 if badge else 0),
                    "size": 21,
                    "color": "#E6FFFFFF",
                    "bold": True,
                }
            )
        if badge:
            layers.append(
                {
                    "type": "pill",
                    "text": badge,
                    "right": SIZE - PAD,
                    "y": PAD - 3,
                    "size": 17,
                    "h_pad": 13,
                    "v_pad": 6,
                    "bg": "dominant_dark:99",
                    "color": "#FFFFFF",
                }
            )
        return layers

    def _footer_layers(self) -> list[dict]:
        layers: list[dict] = []
        y = SIZE - PAD
        if self.duration_ms > 0:
            layers.extend(
                [
                    {
                        "type": "text",
                        "text": _fmt_time(self.position_ms),
                        "x": PAD,
                        "y": y,
                        "max_w": 120,
                        "size": 19,
                        "color": "#CCFFFFFF",
                        "anchor": "bottom",
                    },
                    {
                        "type": "text",
                        "text": _fmt_time(self.duration_ms),
                        "x": SIZE - PAD - 120,
                        "y": y,
                        "max_w": 120,
                        "size": 19,
                        "color": "#CCFFFFFF",
                        "align": "right",
                        "anchor": "bottom",
                    },
                    {
                        "type": "progress",
                        "x": PAD,
                        "y": y - 38,
                        "w": CONTENT_W,
                        "h": 8,
                        "value": self.position_ms,
                        "total": self.duration_ms,
                        "bg": "#48FFFFFF",
                        "fg": "#FFFFFF",
                    },
                ]
            )
            y -= 56
        if self.subtitle:
            layers.append(
                {
                    "type": "text",
                    "text": self.subtitle,
                    "x": PAD,
                    "y": y,
                    "max_w": CONTENT_W,
                    "size": 25,
                    "color": "#DCFFFFFF",
                    "anchor": "bottom",
                    "max_lines": 1,
                }
            )
            y -= 36
        layers.append(
            {
                "type": "text",
                "text": self.display_title,
                "x": PAD,
                "y": y,
                "max_w": CONTENT_W,
                "size": 38,
                "color": "#FFFFFF",
                "bold": True,
                "anchor": "bottom",
                "max_lines": 2,
            }
        )
        return layers

    def build_layers(self) -> list[dict]:
        return [*self._background_layers(), *self._header_layers(), *self._footer_layers()]

    async def render_card(self, *, as_image: bool) -> tuple[dict, str]:
        if as_image:
            fmt, mime_type, display_name, radius, max_bytes = "jpeg", "image/jpeg", "now_playing.jpg", 0, 0
        else:
            fmt, mime_type, display_name, radius, max_bytes = "webp", "image/webp.wasticker", "now_playing.webp", 56, 95_000
        card = await sdk.mem.render_layers(
            self.build_layers(),
            width=SIZE,
            height=SIZE,
            radius=radius,
            bg="dominant_dark",
            dominant_from=self.art_mem_id,
            format=fmt,
            quality=75,
            display_name=display_name,
            mime_type=mime_type,
            max_bytes=max_bytes,
        )
        return card, mime_type


async def _cleanup_temp(track: Track) -> None:
    for mid in track.temp_ids:
        try:
            await sdk.mem.delete(mid)
        except SdkError:
            pass


async def _send_card(ctx, track: Track, *, as_image: bool) -> None:
    card: dict | None = None
    try:
        card, mime_type = await track.render_card(as_image=as_image)
        card_id = card.get("mem_id")
        if not card_id:
            await ctx.insert(track.caption)
            sdk.toast("Card render failed")
            return
        await sdk.commit_media(
            card_id,
            mime_type=mime_type,
            target_package=ctx.package,
            description="Now Playing",
        )
    except PermissionDenied:
        sdk.toast("Enable Media Keyboard in Settings")
    except SdkError as err:
        kb = f" ({int(card.get('size', 0)) // 1024}KB)" if card else ""
        label = "Image" if as_image else "Sticker"
        sdk.toast(f"{label} insert failed: {err.reason}{kb}")
    finally:
        await _cleanup_temp(track)


@s.cmd("now", suffix="$", match="start")
async def now_playing(ctx):
    gen_card = "-stk" in ctx.flags or "-img" in ctx.flags
    try:
        info = await sdk.now_playing(include_art=gen_card)
    except PermissionDenied:
        sdk.toast("Grant Notification Access in Settings")
        return
    except SdkError:
        sdk.toast("Could not read media info")
        return

    if not info:
        sdk.toast("Nothing playing right now")
        return

    track = Track.from_dict(info)
    if not gen_card:
        await ctx.insert(track.caption)
        return

    await _send_card(ctx, track, as_image="-img" in ctx.flags)
