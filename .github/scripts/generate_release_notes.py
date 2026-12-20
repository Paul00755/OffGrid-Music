#!/usr/bin/env python3
"""
Computes the next semantic version and builds a high-level, plain-language,
emoji-free changelog covering ALL meaningful changes between the previous
release and HEAD for OffGrid Music.

Combines three layers so both single commits and large multi-prompt pushes
(or multi-commit merges from `test` -> `main`) read clearly for end users:
  1. Logical commit parsing (unwrapping soft-wrapped paragraphs and bullets so
     no sentences split mid-thought, and stripping internal class/code jargon).
  2. Net-diff feature & domain synthesis across EVERY changed production file
     ranked by real impact (ignoring moved/re-indented lines so old features
     are never falsely re-announced, and grouping multi-commit work per feature).
  3. Optional Gemini summarization when GEMINI_API_KEY is configured in CI,
     with balanced, high-level deterministic synthesis as the primary baseline.
"""

from dataclasses import dataclass
import json
import os
import re
import subprocess
import sys
import time
import unicodedata
import urllib.error
import urllib.request
from typing import Callable, Dict, Iterable, List, Optional, Set, Tuple

MAX_TOTAL_BULLETS = 28
MAX_PER_SECTION = 13

PRODUCTION_BRANCHES = {"main", "master"}

# Used ONLY when a Kotlin file is newly added (status starts with 'A'), never
# when an existing file is lightly refactored or restyled.
EXACT_NEW_FILE_FEATURES: Dict[str, Tuple[str, str, str]] = {
    "VoiceBoostAudioProcessor.kt": (
        "voice_boost",
        "Highlights",
        "Added Voice Boost in Audio & Sound settings to reduce background music and enhance vocals cleanly",
    ),
    "SignInSyncDecisionCoordinator.kt": (
        "sync_safety",
        "Highlights",
        "Strengthened sign-in and cloud backup safety with guided conflict resolution so existing libraries are never overwritten",
    ),
    "SignInSyncDecisionDialogs.kt": (
        "sync_safety",
        "Highlights",
        "Strengthened sign-in and cloud backup safety with guided conflict resolution so existing libraries are never overwritten",
    ),
    "StorySlideImageGenerator.kt": (
        "story_wrap",
        "Highlights",
        "Upgraded Story Wrap (OffGrid Wrapped) with refreshed story cards and high-resolution slide saving and sharing",
    ),
    "AdaptiveLayoutMetrics.kt": (
        "adaptive_layout",
        "Improvements",
        "Introduced adaptive layout scaling across screens, dialogs, and player controls for smoother fit on all screen sizes",
    ),
    "SmartShuffleEngine.kt": (
        "smart_shuffle",
        "Highlights",
        "Added Smart Shuffle (Smart Queue) to dynamically reorder your queue based on listening history and genre preferences",
    ),
    "BottomNavOrderManagerCard.kt": (
        "bottom_nav",
        "Highlights",
        "Added bottom navigation bar reordering in Settings so you can arrange tabs in your preferred order",
    ),
    "GeminiApiKeyGuideDialog.kt": (
        "gemini_guide",
        "Highlights",
        "Added a step-by-step guide in Settings showing how to create and add your Gemini API key",
    ),
    "PreviousQueuesScreen.kt": (
        "previous_queues",
        "Highlights",
        "Added Previous Queues (A–D) on Home and Up Next with dedicated sheets, Resume or Start from Beginning restore, Make Playlist, and M3U export",
    ),
    "CastDualVolume.kt": (
        "cast_dual_volume",
        "Highlights",
        "Added Dual Cast Volume so hardware buttons and notifications let you control both TV cast volume and phone media volume while casting",
    ),
    "CastVolumeHudOverlay.kt": (
        "cast_dual_volume",
        "Highlights",
        "Added Dual Cast Volume so hardware buttons and notifications let you control both TV cast volume and phone media volume while casting",
    ),
    "ExternalAudioPlayerActivity.kt": (
        "external_audio",
        "Highlights",
        "Added an isolated External Audio Player with audio focus handoff, live elapsed/total time in the notification, and instant auto-dismiss when finished",
    ),
    "ExternalAudioPlaybackService.kt": (
        "external_audio",
        "Highlights",
        "Added an isolated External Audio Player with audio focus handoff, live elapsed/total time in the notification, and instant auto-dismiss when finished",
    ),
    "ThemeScheduleHelper.kt": (
        "theme_schedule",
        "Highlights",
        "Added an optional Dark/AMOLED Theme Schedule in Settings with an editable 12h/24h time picker",
    ),
    "OnboardingLaunchIntro.kt": (
        "onboarding_intro",
        "Highlights",
        "Redesigned Onboarding with an open-canvas flow and a smooth 3.4-second animated launch intro",
    ),
    "ArtistUtils.kt": (
        "artist_grouping",
        "Improvements",
        "Upgraded smart artist grouping with watermark cleaning (e.g., MassTamilan), acronym matching (e.g., SPB / S.P.B, A.R. Rahman), normalized local-sync saving, and dedicated Artist/Album pages",
    ),
    "ArtistAboutScreen.kt": (
        "artist_grouping",
        "Improvements",
        "Upgraded smart artist grouping with watermark cleaning (e.g., MassTamilan), acronym matching (e.g., SPB / S.P.B, A.R. Rahman), normalized local-sync saving, and dedicated Artist/Album pages",
    ),
    "ArtistDetailScreen.kt": (
        "artist_grouping",
        "Improvements",
        "Upgraded smart artist grouping with watermark cleaning (e.g., MassTamilan), acronym matching (e.g., SPB / S.P.B, A.R. Rahman), normalized local-sync saving, and dedicated Artist/Album pages",
    ),
    "AlbumDetailScreen.kt": (
        "artist_grouping",
        "Improvements",
        "Upgraded smart artist grouping with watermark cleaning (e.g., MassTamilan), acronym matching (e.g., SPB / S.P.B, A.R. Rahman), normalized local-sync saving, and dedicated Artist/Album pages",
    ),
    "NormalizeAudioSettingsBlock.kt": (
        "normalize_alerts",
        "Improvements",
        "Improved Normalize Audio with live status updates and in-app alert dialogs alongside inline notices when Equalizer or Voice Boost conflicts",
    ),
    "NowPlayingCurrentLyricBanner.kt": (
        "now_playing_polish",
        "Improvements",
        "Refined all 4 Now Playing layouts with centered full-size artwork, single centered synced lyric line, volume-first split/floating window priority, idle icon scaling when extras are off, Vinyl Turntable light mode, clickable artist links, and Keep Screen Awake with Battery Saver guard",
    ),
}

# Patterns for internal code lines that do not represent user-facing functionality.
TRIVIAL_DIFF_LINE_RE = re.compile(
    r"^(import |package |@OptIn|@Composable|@Preview|/\*|\*|\*/|//|override fun |private val |val metrics\b|"
    r"RoundedCornerShape\(metrics\.|Modifier\b|\.padding\(|\.fillMax)"
)

INTERNAL_JARGON_SUFFIX_RE = re.compile(
    r"\s+\b(?:in|for|from|on|inside|via)\s+"
    r"(?:[A-Z][A-Za-z0-9_]*(?:Screen|Dialog|Sheet|Manager|Repository|Controller|"
    r"Coordinator|Processor|Renderer|Streamer|Server|Activity|Service|ViewModel|Worker|Preferences|Metrics|Generator|Card)|"
    r"[A-Za-z0-9_]+\.kt)\b\.?$"
)

# Standalone camelCase / PascalCase code symbol detector (2+ humps, e.g. CastTvFrameRenderer, isNewUser).
CODE_IDENT_RE = re.compile(
    r"\b(?:[a-z]+[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]+)*|[A-Z][a-z0-9]+[A-Z][A-Za-z0-9]+)\b"
)


@dataclass
class FileDiffSummary:
    status: str
    path: str
    basename: str
    added_count: int
    deleted_count: int
    added_lines: List[str]
    removed_lines: List[str]
    net_added_lines: List[str]
    meaningful_net_count: int
    net_added_blob: str
    removed_blob: str

    @property
    def churn(self) -> int:
        return self.added_count + self.deleted_count

    @property
    def is_new(self) -> bool:
        return self.status.startswith("A")


def run_git(*args: str) -> str:
    proc = subprocess.run(
        ["git", *args],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    return proc.stdout.strip() if proc.returncode == 0 else ""


def git_ref_exists(ref: str) -> bool:
    if not ref:
        return False
    proc = subprocess.run(
        ["git", "rev-parse", "--verify", "--quiet", ref],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    return proc.returncode == 0


def git_rev_parse(ref: str) -> str:
    return run_git("rev-parse", ref)


def parse_semver(text: str) -> Optional[Tuple[int, int, int]]:
    m = re.match(r"^v?(\d+)\.(\d+)\.(\d+)$", text.strip())
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)))


def strip_emojis(text: str) -> str:
    out = []
    for ch in text:
        cp = ord(ch)
        cat = unicodedata.category(ch)
        if (
            cat == "So"
            or cp in (0xFE0E, 0xFE0F, 0x200D)
            or 0x1F000 <= cp <= 0x1FAFF
            or 0x2600 <= cp <= 0x27BF
        ):
            continue
        out.append(ch)
    return re.sub(r"\s{2,}", " ", "".join(out)).strip()


def split_camel_case(name: str) -> str:
    s = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", name)
    s = re.sub(r"([A-Z]+)([A-Z][a-z])", r"\1 \2", s)
    return re.sub(r"\s+", " ", s).strip()


def classify_bucket(text: str) -> str:
    lower = text.lower().strip()
    if re.match(
        r"^(fixed|fix|resolved|prevented|corrected|patched|stopped|avoided|repaired|repair)\b", lower
    ) or any(
        kw in lower
        for kw in ("bug", "crash", "issue", "freeze", "broken", "error", "glitch", "flicker", "stall")
    ):
        return "Fixes"
    if re.match(
        r"^(added|add|introduced|new|enabled|implemented|created|strengthened|upgraded|introduced)\b",
        lower,
    ):
        return "Highlights"
    return "Improvements"


def humanize_technical_terms(text: str) -> str:
    """Replaces raw code identifiers and low-level CI/git phrasing with plain language."""
    cleaned = INTERNAL_JARGON_SUFFIX_RE.sub("", text).strip()

    replacements = [
        (r"\bURL busting\b", "fresh stream caching"),
        (r"\ba\s+nonce-based stream URL\b", "fresh track streaming links"),
        (r"\bnonce-based stream URL\b", "fresh track streaming links"),
        (r"\bHLS session reset\b", "cast stream reset"),
        (r"\bfinished HLS sessions\b", "completed cast sessions"),
        (r"\bHLS segment prewarming and preemption mechanisms\b", "predictive cast pre-buffering"),
        (r"\bHLS\b", "cast stream"),
        (r"\bseek hints\b", "faster track seeking"),
        (r"\bVOD transitions\b", "track transitions"),
        (r"\bliveness tracking\b", "connection health checks"),
        (r"\bload stall watchdog\b", "stall recovery"),
        (r"\bEXACT seek parameters\b", "precise playback seek timing"),
        (r"\bCastTvFrameRenderer\b", "cast TV screen"),
        (r"\bCastHlsStreamer\b", "cast streaming engine"),
        (r"\bLocalCastMediaServer\b", "local cast media server"),
        (r"\bCastManager\b", "Google Cast controller"),
        (r"\bMainActivity\b", "the app"),
        (r"\bPlaybackManager\b", "playback engine"),
        (r"\bUserPreferences\b", "settings preferences"),
        (r"\bCloudSyncRepository\b", "cloud backup sync"),
        (r"\bAutoBackupWorker\b", "automatic backup"),
        (r"\bisNewUser status\b", "first-time sign-in detection"),
        (r"\bAdaptiveDialogWindow component\b", "adaptive dialog sizing"),
        (r"\bhi-res artwork migration version\b", "high-resolution album art support"),
        (r"\bsmart playlist screen\b", "Smart Playlists screen"),
        (r"\badjusted layout margins\b", "refined layout spacing"),
    ]
    for pattern, repl in replacements:
        cleaned = re.sub(pattern, repl, cleaned, flags=re.IGNORECASE)

    # Known product names stay intact; other camelCase code symbols are spaced out cleanly
    known_brand = {"OffGrid", "Music3", "Media3", "SmartShuffle", "VoiceBoost", "GitHub", "YouTube"}

    def _replace_ident(match: re.Match) -> str:
        tok = match.group(0)
        if tok in known_brand or tok.startswith("v1") or "." in tok:
            return tok
        spaced = split_camel_case(tok).lower()
        return spaced

    cleaned = CODE_IDENT_RE.sub(_replace_ident, cleaned)
    cleaned = re.sub(r"\s{2,}", " ", cleaned).strip()
    return cleaned


def to_plain_note(raw: str) -> Optional[str]:
    cleaned = strip_emojis(raw)
    cleaned = re.sub(r"<[^>]*>", "", cleaned)
    cleaned = cleaned.replace("**", "").replace("__", "").replace("`", "")
    cleaned = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", cleaned)
    cleaned = re.sub(r"^[-*•]\s+", "", cleaned).strip()
    cleaned = re.sub(r"\s*\(#[0-9]+\)\s*$", "", cleaned)
    cleaned = re.sub(r"\s*\([0-9a-f]{7,40}\)\s*$", "", cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()

    if not cleaned or len(cleaned) < 8:
        return None

    # Drop obvious sentence fragments left over from malformed commit messages
    if cleaned.lower().endswith((" also, add", " also add", " and", " or", " the", " to", " for", " with")):
        cleaned = re.sub(r"[,.]?\s*(?:also,?\s*add|and|or|the|to|for|with)$", "", cleaned, flags=re.IGNORECASE).strip()
        if len(cleaned) < 12:
            return None

    lower = cleaned.lower()
    if (
        lower.startswith("merge ")
        or lower.startswith("revert ")
        or lower.startswith('revert "')
        or lower.startswith("signed-off-by:")
        or lower.startswith("co-authored-by:")
        or lower.startswith("change-id:")
        or lower.startswith("http://")
        or lower.startswith("https://")
        or re.match(r"^(ci|build|test|chore\(release\))\b(\([^)]*\))?!?:\s*", lower)
        or lower in ("update", "updates", "changes", "wip", "misc", "fix", "fixes")
    ):
        return None

    prefix_map = [
        (
            r"^(?:fix|bugfix|hotfix)(?:\([^)]*\))?!?:\s*",
            "Fixed ",
            {
                "fix", "fixed", "fixes", "resolve", "resolved", "prevent", "prevented",
                "correct", "corrected", "patch", "patched", "stop", "stopped",
                "repair", "repaired", "handle", "handled", "avoid", "avoided",
            },
        ),
        (
            r"^(?:feat|feature)(?:\([^)]*\))?!?:\s*",
            "Added ",
            {
                "add", "added", "adds", "introduce", "introduced", "enable", "enabled",
                "implement", "implemented", "create", "created", "support", "supported",
                "enhance", "enhanced", "improve", "improved", "update", "updated",
                "upgrade", "upgraded", "allow", "allowed", "integrate", "integrated",
                "build", "built",
            },
        ),
        (
            r"^perf(?:\([^)]*\))?!?:\s*",
            "Improved ",
            {"improve", "improved", "optimize", "optimized", "reduce", "reduced", "enhance", "enhanced"},
        ),
        (
            r"^(?:refactor|chore)(?:\([^)]*\))?!?:\s*",
            "Improved ",
            {
                "refine", "refined", "clean", "cleaned", "simplify", "simplified",
                "improve", "improved", "update", "updated", "upgrade", "upgraded",
                "standardize", "standardized", "migrate", "migrated", "add", "added",
                "remove", "removed", "configure", "configured", "fix", "fixed",
            },
        ),
        (
            r"^(?:style|ui|ux)(?:\([^)]*\))?!?:\s*",
            "Updated ",
            {
                "update", "updated", "polish", "polished", "refine", "refined",
                "add", "added", "fix", "fixed", "improve", "improved", "upgrade", "upgraded",
            },
        ),
        (
            r"^docs(?:\([^)]*\))?!?:\s*",
            "Updated guide for ",
            {"update", "updated", "add", "added", "document", "documented", "improve", "improved"},
        ),
    ]

    past_tense_map = {
        "add": "Added",
        "adds": "Added",
        "allow": "Allowed",
        "avoid": "Avoided",
        "build": "Built",
        "bump": "Updated",
        "clean": "Cleaned up",
        "configure": "Configured",
        "correct": "Corrected",
        "create": "Created",
        "disable": "Disabled",
        "document": "Documented",
        "enable": "Enabled",
        "enhance": "Enhanced",
        "extend": "Extended",
        "fix": "Fixed",
        "fixes": "Fixed",
        "handle": "Handled",
        "hide": "Hid",
        "implement": "Implemented",
        "improve": "Improved",
        "include": "Included",
        "increase": "Increased",
        "integrate": "Integrated",
        "introduce": "Introduced",
        "keep": "Kept",
        "make": "Made",
        "migrate": "Updated",
        "optimize": "Optimized",
        "pass": "Added support for",
        "patch": "Patched",
        "polish": "Polished",
        "prevent": "Prevented",
        "reduce": "Reduced",
        "refine": "Refined",
        "remove": "Removed",
        "rename": "Renamed",
        "repair": "Repaired",
        "resolve": "Resolved",
        "restore": "Restored",
        "simplify": "Simplified",
        "standardize": "Standardized",
        "stop": "Stopped",
        "support": "Added support for",
        "sync": "Synced",
        "track": "Tracked",
        "update": "Updated",
        "upgrade": "Upgraded",
        "use": "Updated",
    }

    matched_prefix = False
    for pattern, replacement, leading_verbs in prefix_map:
        if re.match(pattern, cleaned, flags=re.IGNORECASE):
            matched_prefix = True
            rest = re.sub(pattern, "", cleaned, count=1, flags=re.IGNORECASE).strip()
            if not rest:
                return None
            first_word_match = re.match(r"^([A-Za-z]+)\b(.*)$", rest)
            if first_word_match and first_word_match.group(1).lower() in leading_verbs:
                lead = first_word_match.group(1).lower()
                tail = first_word_match.group(2)
                verb = past_tense_map.get(lead, first_word_match.group(1).capitalize())
                cleaned = f"{verb}{tail}".strip()
            else:
                # Avoid awkward constructs like "Fixed support X" when "support" is the first word after fix:
                if first_word_match and first_word_match.group(1).lower() == "support":
                    cleaned = f"Fixed issue with {first_word_match.group(2).strip()}"
                else:
                    if replacement.endswith(" ") and rest[:1].isupper() and not rest[:2].isupper():
                        rest = rest[:1].lower() + rest[1:]
                    cleaned = replacement + rest
            break

    if not matched_prefix:
        first_word_match = re.match(r"^([A-Za-z]+)\b(.*)$", cleaned)
        if first_word_match:
            lead = first_word_match.group(1).lower()
            if lead in past_tense_map and not first_word_match.group(1).isupper():
                cleaned = f"{past_tense_map[lead]}{first_word_match.group(2)}".strip()

    cleaned = humanize_technical_terms(cleaned)
    # Strip trailing internal-only CI/changelog clauses joined onto a real commit subject
    cleaned = re.sub(
        r"\s+and\s+(?:improve|update|fix)\s+(?:main\s+)?changelog\s+diffing\b.*$",
        "",
        cleaned,
        flags=re.IGNORECASE,
    ).strip()
    if not cleaned or len(cleaned) < 10:
        return None

    if cleaned[0].islower():
        cleaned = cleaned[0].upper() + cleaned[1:]

    cleaned = cleaned.rstrip(" .;:,")
    return cleaned


def normalize_tokens(text: str) -> Set[str]:
    stop = {
        "the", "and", "for", "with", "that", "this", "from", "into", "your", "when",
        "added", "fixed", "improved", "updated", "refined", "upgraded", "new", "app",
        "screen", "option", "setting", "settings", "feature", "support", "now", "more",
        "all", "across", "during", "while", "using", "cleaner", "better", "smoother",
    }
    words = re.findall(r"[a-z0-9]{3,}", text.lower())
    return {w for w in words if w not in stop}


def is_similar_entry(candidate: str, existing_list: List[str]) -> bool:
    cand_lower = candidate.lower()
    cand_tokens = normalize_tokens(candidate)
    for existing in existing_list:
        ex_lower = existing.lower()
        if cand_lower == ex_lower or cand_lower in ex_lower or ex_lower in cand_lower:
            return True
        ex_tokens = normalize_tokens(existing)
        if cand_tokens and ex_tokens:
            overlap = len(cand_tokens & ex_tokens)
            smaller = min(len(cand_tokens), len(ex_tokens))
            if smaller >= 2 and (overlap / smaller) >= 0.70:
                return True
    return False


def is_internal_repo_only_note(text: str) -> bool:
    low = text.lower().strip()
    internal_markers = (
        "readme",
        "ci isolation",
        "ci/cd",
        "github actions",
        "workflow",
        "build-apk",
        "release-notification",
        "unit test",
        "robolectric",
        "test branch",
        "main/test",
        "release note generation",
        "changelog generation",
        "adaptive dialog sizing",
        "layout spacing",
    )
    has_internal = any(m in low for m in internal_markers)
    has_app_feature = any(
        m in low
        for m in (
            "player",
            "playback",
            "mini-player",
            "mini player",
            "waveform",
            "lyrics",
            "volume",
            "voice boost",
            "cast",
            "home feed",
            "equalizer",
            "playlist",
            "shuffle",
            "jam",
            "theme",
            "widget",
            "stats",
            "sleep timer",
            "wrapped",
            "share card",
            "backup",
            "sign-in",
        )
    )
    return has_internal and not has_app_feature


def parse_wrapped_body_items(body: str) -> List[str]:
    """
    Unwraps soft-wrapped prose paragraphs and multi-line bullet lists in a git commit
    body into complete logical sentences/items without splitting mid-sentence.
    """
    if not body:
        return []

    normalized = body.replace("\r\n", "\n").replace("\r", "\n")
    paragraphs = re.split(r"\n\s*\n+", normalized)
    logical_items: List[str] = []

    bullet_re = re.compile(r"^(?:[-*•]|\d+[.)])\s+(.*)$")

    for block in paragraphs:
        lines = [ln.strip() for ln in block.splitlines() if ln.strip()]
        if not lines:
            continue

        # Check if this block contains bullet points
        if any(bullet_re.match(ln) for ln in lines):
            current_bullet = ""
            for ln in lines:
                bm = bullet_re.match(ln)
                if bm:
                    if current_bullet:
                        logical_items.append(current_bullet)
                    current_bullet = bm.group(1).strip()
                elif current_bullet:
                    current_bullet = f"{current_bullet} {ln}"
                else:
                    current_bullet = ln
            if current_bullet:
                logical_items.append(current_bullet)
        else:
            # Prose paragraph: join soft wraps into complete text first, then split on clean sentence boundaries
            joined = " ".join(lines)
            sentences = re.split(r"(?<=[.!?])\s+(?=[A-Z])", joined)
            for sent in sentences:
                s = sent.strip()
                if s:
                    logical_items.append(s)

    return logical_items


def collect_commit_entries(base_ref: str) -> List[Tuple[str, str]]:
    """
    Collects unwrapped commit subjects & body sentences across base_ref..HEAD.
    Drops both `Revert "<X>"` commits and any commit `<X>` they reverted.
    """
    sep_commit = "---OFFGRID_COMMIT_SEP---"
    sep_field = "---OFFGRID_FIELD_SEP---"
    fmt = f"%s{sep_field}%b{sep_commit}"

    if base_ref:
        raw_log = run_git("log", "--no-merges", f"{base_ref}..HEAD", f"--pretty=format:{fmt}")
    else:
        raw_log = run_git("log", "--no-merges", "-n", "12", f"--pretty=format:{fmt}")

    if not raw_log:
        return []

    raw_entries: List[Tuple[str, str]] = []
    reverted_subjects: Set[str] = set()
    revert_re = re.compile(r'^Revert\s+"(.+)"$', re.IGNORECASE)

    for entry in raw_log.split(sep_commit):
        entry = entry.strip()
        if not entry:
            continue
        parts = entry.split(sep_field, 1)
        subject = parts[0].strip()
        body = parts[1].strip() if len(parts) > 1 else ""
        rev_m = revert_re.match(subject)
        if rev_m:
            reverted_subjects.add(rev_m.group(1).strip().lower())
            continue
        if subject.lower().startswith("revert "):
            continue
        raw_entries.append((subject, body))

    return [
        (subj, body)
        for subj, body in raw_entries
        if subj.lower() not in reverted_subjects
    ]


def collect_commit_notes(base_ref: str) -> List[Tuple[str, str]]:
    """
    Converts commits from base_ref..HEAD into clean plain-language (bucket, text) items.
    Returns list of (bucket, plain_text).
    """
    return [(b, plain) for b, plain, _raw in _collect_commit_notes_with_raw(base_ref)]


def _collect_commit_notes_with_raw(base_ref: str) -> List[Tuple[str, str, str]]:
    entries = collect_commit_entries(base_ref)
    if not entries:
        return []

    results: List[Tuple[str, str, str]] = []
    seen_texts: List[str] = []

    for subject, body in entries:
        subj_note = to_plain_note(subject)
        if subj_note and not is_similar_entry(subj_note, seen_texts):
            seen_texts.append(subj_note)
            results.append((classify_bucket(subj_note), subj_note, subject))

        for raw_item in parse_wrapped_body_items(body):
            body_note = to_plain_note(raw_item)
            if (
                body_note
                and len(body_note) >= 14
                and not is_similar_entry(body_note, seen_texts)
            ):
                seen_texts.append(body_note)
                results.append((classify_bucket(body_note), body_note, raw_item))

    return results


def get_diff_stats(base_ref: str) -> Tuple[List[Tuple[str, str]], Dict[str, int]]:
    """
    Returns:
      - list of (status, filepath) from `git diff --name-status`
      - dict of filepath -> total changed lines (added + deleted)
    """
    files, add_del = get_detailed_diff_stats(base_ref)
    line_counts = {path: a + d for path, (a, d) in add_del.items()}
    return files, line_counts


def get_detailed_diff_stats(base_ref: str) -> Tuple[List[Tuple[str, str]], Dict[str, Tuple[int, int]]]:
    if not base_ref:
        return [], {}

    name_status_raw = run_git("diff", "--name-status", f"{base_ref}..HEAD")
    numstat_raw = run_git("diff", "--numstat", f"{base_ref}..HEAD")

    files: List[Tuple[str, str]] = []
    for line in name_status_raw.splitlines():
        parts = line.split("\t")
        if len(parts) >= 2:
            status = parts[0].strip()
            path = parts[-1].strip()
            files.append((status, path))

    add_del: Dict[str, Tuple[int, int]] = {}
    for line in numstat_raw.splitlines():
        parts = line.split("\t")
        if len(parts) >= 3:
            try:
                added = int(parts[0]) if parts[0].isdigit() else 0
                deleted = int(parts[1]) if parts[1].isdigit() else 0
                add_del[parts[-1].strip()] = (added, deleted)
            except ValueError:
                pass

    return files, add_del


def analyze_prod_diffs(
    base_ref: str,
    changed_files: List[Tuple[str, str]],
    add_del_counts: Dict[str, Tuple[int, int]],
) -> Dict[str, FileDiffSummary]:
    """
    Inspects ALL modified/added production Kotlin files in base_ref..HEAD and separates
    net-added lines from merely moved/refactored lines.
    """
    if not base_ref:
        return {}

    prod_files = [
        (st, p)
        for st, p in changed_files
        if p.startswith("app/src/main/java/") and p.endswith(".kt")
    ]
    if not prod_files:
        return {}

    status_by_path = {p: st for st, p in prod_files}
    raw_diff = run_git("diff", "-U0", f"{base_ref}..HEAD", "--", *[p for _, p in prod_files])

    per_file_added: Dict[str, List[str]] = {p: [] for _, p in prod_files}
    per_file_removed: Dict[str, List[str]] = {p: [] for _, p in prod_files}

    cur_path: Optional[str] = None
    for line in raw_diff.splitlines():
        if line.startswith("diff --git "):
            cur_path = line.split(" b/", 1)[-1].strip()
        elif line.startswith("+++") or line.startswith("---"):
            continue
        elif cur_path and cur_path in per_file_added:
            if line.startswith("+"):
                per_file_added[cur_path].append(line[1:].strip())
            elif line.startswith("-"):
                per_file_removed[cur_path].append(line[1:].strip())

    summaries: Dict[str, FileDiffSummary] = {}
    for st, path in prod_files:
        adds = per_file_added.get(path, [])
        rems = per_file_removed.get(path, [])
        rem_norm = {re.sub(r"\s+", " ", r) for r in rems if len(r) >= 4}
        net_adds = [a for a in adds if re.sub(r"\s+", " ", a) not in rem_norm]
        meaningful_net = [
            a for a in net_adds
            if len(a) >= 6 and not TRIVIAL_DIFF_LINE_RE.match(a)
        ]
        a_cnt, d_cnt = add_del_counts.get(path, (len(adds), len(rems)))
        summaries[path] = FileDiffSummary(
            status=status_by_path.get(path, st),
            path=path,
            basename=os.path.basename(path),
            added_count=a_cnt,
            deleted_count=d_cnt,
            added_lines=adds,
            removed_lines=rems,
            net_added_lines=net_adds,
            meaningful_net_count=len(meaningful_net),
            net_added_blob="\n".join(net_adds),
            removed_blob="\n".join(rems),
        )
    return summaries


def find_files(summaries: Dict[str, FileDiffSummary], *name_substrings: str) -> List[FileDiffSummary]:
    return [
        s for s in summaries.values()
        if any(sub in s.basename or sub in s.path for sub in name_substrings)
    ]


def sum_meaningful(files: Iterable[FileDiffSummary]) -> int:
    return sum(f.meaningful_net_count for f in files)


def sum_churn(files: Iterable[FileDiffSummary]) -> int:
    return sum(f.churn for f in files)


def combined_net_blob(files: Iterable[FileDiffSummary]) -> str:
    return "\n".join(f.net_added_blob for f in files)


def combined_removed_blob(files: Iterable[FileDiffSummary]) -> str:
    return "\n".join(f.removed_blob for f in files)


def is_net_added_marker(marker: str, files: Iterable[FileDiffSummary], case_sensitive: bool = True) -> bool:
    added = combined_net_blob(files)
    removed = combined_removed_blob(files)
    if not case_sensitive:
        return marker.lower() in added.lower() and marker.lower() not in removed.lower()
    return marker in added and marker not in removed


def synthesize_domain_notes(
    summaries: Dict[str, FileDiffSummary],
    commit_text_lower: str,
) -> Tuple[List[Tuple[int, str, str, str]], Set[str]]:
    """
    Examines ALL changed production Kotlin files across the entire base_ref..HEAD
    diff and synthesizes high-level user-facing highlights, improvements, and fixes.

    Returns:
      - list of (priority_score, domain_key, bucket, text)
      - set of domain keys synthesized (so redundant low-level commit bullets for
        those already-synthesized domains can be deduplicated cleanly).
    """
    synthesized: List[Tuple[int, str, str, str]] = []
    covered_domains: Set[str] = set()

    def add_domain(priority: int, domain: str, bucket: str, text: str) -> None:
        covered_domains.add(domain)
        synthesized.append((priority, domain, bucket, text))

    # 1. Newly added standalone features from EXACT_NEW_FILE_FEATURES
    settings_files = find_files(summaries, "SettingsScreen.kt", "SettingsTabRoute.kt", "UserPreferences.kt")
    theme_files = find_files(summaries, "Theme.kt", "ArtworkColorExtractor.kt", "SettingsScreen.kt", "UserPreferences.kt")
    playback_files = find_files(summaries, "PlaybackManager.kt", "AudioNormalizerProcessor.kt", "QueueLoudnessAnalyzer.kt", "AudioRouteManager.kt", "VoiceBoostAudioProcessor.kt")
    cast_files = find_files(summaries, "CastManager.kt", "CastHlsStreamer.kt", "CastTvFrameRenderer.kt", "LocalCastMediaServer.kt", "OffGridCastOptionsProvider.kt")
    jam_files = find_files(summaries, "JamFeatureController.kt", "JamRepository.kt", "JamLibraryFingerprint.kt", "JamScreen.kt", "JamRoomComponents.kt")
    sync_files = find_files(summaries, "SignInSyncDecision", "CloudSyncRepository.kt", "AutoBackupWorker.kt", "AuthManager.kt")
    share_files = find_files(summaries, "ShareStatsCardDialog.kt", "StatsCardImageGenerator.kt", "InputLimits.kt")
    story_files = find_files(summaries, "WrappedStoryDialog.kt", "StorySlideImageGenerator.kt")
    stats_files = find_files(summaries, "ListeningStatsDetailScreen.kt", "DailyListeningBarChart.kt")
    sleep_files = find_files(summaries, "SleepTimerDialog.kt")
    playlist_files = find_files(summaries, "PlaylistsScreen", "SmartPlaylist")
    onboarding_files = find_files(summaries, "OnboardingScreen.kt", "AdaptiveLayoutMetrics.kt")
    update_files = find_files(summaries, "AppUpdateDialog.kt", "AppUpdateRepository.kt", "ReleaseInfo.kt", "SettingsScreen.kt")
    widget_files = find_files(summaries, "WidgetUpdateManager.kt")
    home_files = find_files(summaries, "HomeFeedSections.kt", "HomeScreen")
    bottom_nav_files = find_files(summaries, "BottomNavBar.kt", "BottomNavOrderManagerCard.kt")

    # Voice Boost (Audio & Sound settings)
    if (
        any(f.is_new and f.basename == "VoiceBoostAudioProcessor.kt" for f in summaries.values())
        or is_net_added_marker('"voice_boost"', settings_files + playback_files)
        or is_net_added_marker('title = "Voice Boost"', settings_files)
    ):
        add_domain(
            100,
            "voice_boost",
            "Highlights",
            "Added Voice Boost in Audio & Sound settings to reduce background music and enhance vocals cleanly",
        )

    # Double-Tone Gradient Look (UI & Themes settings)
    if (
        is_net_added_marker("getDoubleToneGradientSync", theme_files)
        or is_net_added_marker("Double tone gradient look", settings_files)
        or "double-tone" in commit_text_lower
        or "double tone" in commit_text_lower
        or "dual-tone" in commit_text_lower
    ):
        add_domain(
            98,
            "double_tone",
            "Highlights",
            "Added Double-Tone Gradient Look toggle in UI & Themes settings to blend two dominant album art colors seamlessly",
        )

    # Sign-In & Cloud Backup Safety Boundaries
    sync_new = any(f.is_new and "SignInSyncDecision" in f.basename for f in sync_files)
    sync_net = sum_meaningful(sync_files)
    if sync_new or (sum_churn(sync_files) >= 120 and sync_net >= 60):
        add_domain(
            96,
            "sync_safety",
            "Highlights",
            "Strengthened sign-in and cloud backup safety boundaries with conflict guards so existing local or cloud libraries are never overwritten",
        )
        if (
            is_net_added_marker("paused", find_files(summaries, "AutoBackupWorker.kt"))
            or "auto-backup" in commit_text_lower
            or "paused or skipped" in commit_text_lower
        ):
            add_domain(
                84,
                "sync_safety",
                "Fixes",
                "Prevented automatic cloud backups from running while sync setup is paused or skipped",
            )

    # Share Card with Custom Message
    if (
        is_net_added_marker("customMessage", share_files)
        or is_net_added_marker("Bottom Note", share_files)
    ):
        add_domain(
            94,
            "share_card",
            "Highlights",
            "Added custom bottom message support (including emojis) to Share Cards with cleaner image exports",
        )
    elif sum_churn(share_files) >= 120 and sum_meaningful(share_files) >= 60:
        add_domain(
            70,
            "share_card",
            "Improvements",
            "Upgraded Share Card visuals and exported image formatting",
        )

    # Story Wrap (OffGrid Wrapped) Upgrade
    if any(f.is_new and f.basename == "StorySlideImageGenerator.kt" for f in story_files):
        add_domain(
            92,
            "story_wrap",
            "Highlights",
            "Upgraded Story Wrap (OffGrid Wrapped) with refreshed story cards and high-resolution slide saving and sharing",
        )
    elif sum_churn(story_files) >= 200 and sum_meaningful(story_files) >= 100:
        add_domain(
            76,
            "story_wrap",
            "Improvements",
            "Upgraded Story Wrap visuals, animations, and slide card layouts",
        )

    # Listening Stats UI Upgrade
    if sum_churn(stats_files) >= 200 and sum_meaningful(stats_files) >= 100:
        if is_net_added_marker('"Morning"', stats_files) and is_net_added_marker('"Late Night"', stats_files):
            add_domain(
                88,
                "stats",
                "Improvements",
                "Upgraded the Listening Stats screen with refreshed charts, time-of-day breakdowns, and cleaner spacing",
            )
        else:
            add_domain(
                74,
                "stats",
                "Improvements",
                "Upgraded Listening Stats charts, summary cards, and layout consistency",
            )

    # Sleep Timer UI Upgrade
    if sum_churn(sleep_files) >= 120 and sum_meaningful(sleep_files) >= 60:
        if (
            is_net_added_marker("isFinalSleepTrack", sleep_files)
            or is_net_added_marker("pausing after current", sleep_files)
            or is_net_added_marker('label = "Hrs"', sleep_files)
            or is_net_added_marker("Compact Custom Track Count", sleep_files)
        ):
            add_domain(
                86,
                "sleep_timer",
                "Improvements",
                "Upgraded the Sleep Timer UI with a refined dial, compact hours/minutes and track-count controls, and final-track status",
            )
        else:
            add_domain(
                72,
                "sleep_timer",
                "Improvements",
                "Upgraded the Sleep Timer dialog visuals and timer controls",
            )

    # In-App Update Notes Viewer in Settings
    if is_net_added_marker("showUpdateNotesDialog", find_files(summaries, "SettingsScreen.kt")) or is_net_added_marker(
        "cached_recent_releases_json", find_files(summaries, "UserPreferences.kt")
    ):
        add_domain(
            82,
            "update_dialog",
            "Highlights",
            "Added recent Update Notes history in Settings and refined the in-app update changelog dialog",
        )
    elif sum_churn(update_files) >= 150 and sum_meaningful(find_files(summaries, "AppUpdate")) >= 60:
        add_domain(
            62,
            "update_dialog",
            "Improvements",
            "Improved in-app update detection, changelog formatting, and adaptive dialog sizing",
        )

    # Google Cast Stability, Queue Updates Respect & TV Visuals (evidence-driven clauses)
    if sum_churn(cast_files) >= 60 or "cast" in commit_text_lower:
        has_branding = is_net_added_marker("appLogoBitmap", cast_files) or "logo branding" in commit_text_lower
        has_idle_wave = is_net_added_marker("drawIdleMusicWaveBlock", cast_files) or "idle wave" in commit_text_lower
        has_upcoming = is_net_added_marker("CastUpcomingTrack", cast_files) or "upcoming track" in commit_text_lower
        has_prefetch = (
            is_net_added_marker("prewarm", cast_files, False)
            or is_net_added_marker("prefetch", cast_files, False)
            or "prefetch" in commit_text_lower
            or "prewarm" in commit_text_lower
        )

        improve_parts: List[str] = []
        if has_branding:
            improve_parts.append("app branding")
        if has_idle_wave:
            improve_parts.append("idle wave animations")
        if has_upcoming:
            improve_parts.append("upcoming track previews")
        if has_prefetch:
            improve_parts.append("faster stream pre-buffering")

        if improve_parts:
            if len(improve_parts) == 1:
                detail = improve_parts[0]
            elif len(improve_parts) == 2:
                detail = f"{improve_parts[0]} and {improve_parts[1]}"
            else:
                detail = ", ".join(improve_parts[:-1]) + f", and {improve_parts[-1]}"
            add_domain(
                85,
                "cast",
                "Improvements",
                f"Enhanced Google Cast TV visuals and streaming responsiveness with {detail}",
            )
        elif sum_churn(cast_files) >= 80:
            add_domain(
                74,
                "cast",
                "Improvements",
                "Improved Google Cast streaming responsiveness, artwork delivery, and TV playback display",
            )

        has_queue = (
            is_net_added_marker("queueSyncGeneration", cast_files)
            or is_net_added_marker("extractRemoteQueueIndex", cast_files)
            or "queue index" in commit_text_lower
            or "playback position" in commit_text_lower
        )
        has_watchdog = is_net_added_marker("loadStallWatchdogJob", cast_files) or "watchdog" in commit_text_lower
        has_replay = (
            "session reset" in commit_text_lower
            or "nonce" in commit_text_lower
            or "eviction" in commit_text_lower
            or is_net_added_marker("cache", find_files(summaries, "CastHlsStreamer.kt"), False)
        )
        has_mediasession = "mediasession" in commit_text_lower or is_net_added_marker("MediaSession", cast_files)

        fix_parts: List[str] = []
        if has_queue:
            fix_parts.append("reliable active queue updates and playback position tracking")
        if has_watchdog:
            fix_parts.append("stalled stream recovery")
        if has_replay:
            fix_parts.append("clean track replays")
        if has_mediasession and not fix_parts:
            fix_parts.append("notification and media session synchronization")

        if fix_parts:
            if len(fix_parts) == 1:
                fix_detail = fix_parts[0]
            elif len(fix_parts) == 2:
                fix_detail = f"{fix_parts[0]} and {fix_parts[1]}"
            else:
                fix_detail = ", ".join(fix_parts[:-1]) + f", and {fix_parts[-1]}"
            add_domain(
                90,
                "cast",
                "Fixes",
                f"Improved Google Cast stability with {fix_detail}",
            )
        elif "cast" in commit_text_lower and any(w in commit_text_lower for w in ("fix", "stability", "sync")):
            add_domain(
                80,
                "cast",
                "Fixes",
                "Improved Google Cast playback stability and state synchronization",
            )

    # Playback Transitions, Crossfade, Normalizer & Error Recovery
    if sum_churn(playback_files) >= 80:
        pb_blob = combined_net_blob(playback_files)
        if "computeCrossfadeGainPair" in pb_blob or "crossfade" in commit_text_lower:
            add_domain(
                78,
                "playback",
                "Improvements",
                "Improved playback transitions with smoother lockstep crossfades and consistent loudness normalization",
            )
        if "classifyPlayerError" in pb_blob or "SONIC_AUDIO_PROCESSOR_RESET" in pb_blob or "STALE_URI_FILE_FALLBACK" in pb_blob:
            add_domain(
                83,
                "playback",
                "Fixes",
                "Fixed automatic playback recovery for audio codec stalls and updated file paths without pause flicker",
            )

    # Playlists & Smart Playlists Upgrade
    if sum_churn(playlist_files) >= 180 and sum_meaningful(playlist_files) >= 90:
        pl_blob = combined_net_blob(playlist_files).lower()
        pl_extras: List[str] = ["refreshed card layouts"]
        if "artwork" in pl_blob or "artwork uri" in commit_text_lower:
            pl_extras.append("artwork metadata support")
        if "existingplaylistnames" in pl_blob or "existing playlist names" in commit_text_lower:
            pl_extras.append("duplicate-name checks")
        pl_detail = (
            pl_extras[0]
            if len(pl_extras) == 1
            else (f"{pl_extras[0]} and {pl_extras[1]}" if len(pl_extras) == 2 else ", ".join(pl_extras[:-1]) + f", and {pl_extras[-1]}")
        )
        add_domain(
            75,
            "playlists",
            "Improvements",
            f"Upgraded Playlists and Smart Playlists with {pl_detail}",
        )

    # Playlist queue actions & Playlist Detail add-song position toggle
    if is_net_added_marker("onPlayPlaylistNext", find_files(summaries, "PlaylistsScreen", "PlaylistDetailScreen.kt")) or is_net_added_marker(
        "playlist_menu_add_song_position", find_files(summaries, "PlaylistDetailScreen.kt")
    ):
        add_domain(
            79,
            "playlist_actions",
            "Highlights",
            "Added Play Next and Add to Queue actions for playlists, plus a Top/Bottom add-song position toggle directly inside Playlist Detail",
        )

    # Sonic Studio & DNA Engine
    sonic_files = find_files(summaries, "SonicStudioSheet.kt", "SonicStudioEngine.kt")
    if sum_churn(sonic_files) >= 120 and sum_meaningful(sonic_files) >= 60:
        add_domain(
            90,
            "sonic_studio",
            "Improvements",
            "Upgraded Sonic Studio & DNA with smoother open/close and drag handling, offline mood and vocal-texture song matching (no API key needed), refined A-B repeat, and Play Next / Add to Queue actions",
        )

    # Equalizer UI & dragging
    eq_files = find_files(summaries, "EqualizerVisualizer.kt")
    if sum_churn(eq_files) >= 100 and sum_meaningful(eq_files) >= 50:
        add_domain(
            82,
            "equalizer_ui",
            "Improvements",
            "Upgraded the Equalizer UI with smoother curve dragging and clearer visibility in both Light and Dark modes",
        )

    # Live Lyrics Widget corner glow
    if sum_churn(find_files(summaries, "WidgetBitmapRenderer.kt")) >= 60:
        add_domain(
            73,
            "widgets",
            "Improvements",
            "Refined the Live Lyrics widget with subtle corner-only gradient glow and cleaner center legibility",
        )

    # Search lag fix & alias search
    if sum_churn(find_files(summaries, "SearchScreen.kt")) >= 60:
        add_domain(
            88,
            "search_perf",
            "Fixes",
            "Fixed keyboard lag when switching to the Artists filter in Search by precomputing artist, album, and folder indexes off the main thread with alias-aware matching",
        )

    # Tag Editor & Search Online Covers IME fix
    if sum_churn(find_files(summaries, "TagEditorDialog.kt")) >= 10:
        add_domain(
            85,
            "tag_editor",
            "Fixes",
            "Fixed the Search Online Covers dialog collapsing when the keyboard opens and ensured saving tags no longer interrupts active playback",
        )

    # Turbo drag-to-reorder
    if sum_churn(find_files(summaries, "ReorderableLazyListState.kt")) >= 30:
        add_domain(
            76,
            "drag_reorder",
            "Improvements",
            "Added accelerated edge scrolling when dragging songs to the top or bottom of long lists while keeping normal precision for short moves",
        )

    # Auto-Fetch Lyrics toggle & AI key gating
    if sum_churn(find_files(summaries, "LyricsFetcher.kt")) >= 10 or is_net_added_marker(
        "auto_fetch_lyrics_enabled", settings_files
    ):
        add_domain(
            77,
            "lyrics_controls",
            "Improvements",
            "Added an Auto-Fetch Lyrics toggle in Settings and gated Translate/Transcribe actions behind a verified Gemini API key with a clear setup guide when lyrics are missing",
        )

    # Updated default settings (non-destructive)
    prefs_net = combined_net_blob(find_files(summaries, "UserPreferences.kt"))
    if "KEEP_SCREEN_AWAKE] = true" in prefs_net or 'PLAYLIST_ADD_SONG_POSITION] = "TOP"' in prefs_net:
        add_domain(
            74,
            "default_settings",
            "Improvements",
            "Updated default settings for new installs (Keep Screen Awake ON, Playlist Add Position TOP, Database Storage Tier Maximum, 30s-360s duration filter) without changing existing users' saved settings",
        )

    # Onboarding & Adaptive Layout Scaling
    has_onboarding_intro = any(f.is_new and f.basename == "OnboardingLaunchIntro.kt" for f in summaries.values())
    has_adaptive = any(f.is_new and f.basename == "AdaptiveLayoutMetrics.kt" for f in onboarding_files)
    has_onboarding_upgrade = sum_churn(find_files(summaries, "OnboardingScreen.kt")) >= 200
    if has_adaptive and has_onboarding_upgrade:
        add_domain(
            77,
            "adaptive_layout",
            "Improvements",
            "Upgraded Onboarding and added adaptive layout scaling across screens, dialogs, and navigation controls for all device sizes",
        )
    elif has_adaptive:
        add_domain(
            71,
            "adaptive_layout",
            "Improvements",
            "Added adaptive layout scaling across dialogs, player controls, and navigation bars for better fit on all screen sizes",
        )
    elif has_onboarding_upgrade and not has_onboarding_intro:
        add_domain(
            71,
            "onboarding",
            "Improvements",
            "Upgraded the Onboarding welcome screens and visual polish",
        )

    # OffGrid Jam Playback Sync & Cloud Cleanup (evidence-driven)
    if sum_churn(jam_files) >= 80:
        jam_blob = combined_net_blob(jam_files).lower()
        jam_parts: List[str] = ["playback synchronization"]
        if "phonetic" in jam_blob or "fingerprint" in jam_blob or "match" in commit_text_lower:
            jam_parts.append("multi-language song matching")
        if "isexpiredforcloudcleanup" in jam_blob or "cleanup" in commit_text_lower or "expired" in commit_text_lower:
            jam_parts.append("automatic cleanup of expired cloud sessions")
        if len(jam_parts) == 1:
            jam_detail = jam_parts[0]
        elif len(jam_parts) == 2:
            jam_detail = f"{jam_parts[0]} and {jam_parts[1]}"
        else:
            jam_detail = ", ".join(jam_parts[:-1]) + f", and {jam_parts[-1]}"
        add_domain(
            79,
            "jam",
            "Improvements",
            f"Improved OffGrid Jam {jam_detail}",
        )

    # Home Screen Widgets
    if sum_churn(widget_files) >= 80 and sum_meaningful(widget_files) >= 40:
        add_domain(
            68,
            "widgets",
            "Improvements",
            "Refined Home Screen widget sizing, layout balance, and artwork rendering",
        )

    # Home Feed Visuals & Trend Polish (only on substantial actual changes, not old markers!)
    if sum_churn(home_files) >= 120 and sum_meaningful(home_files) >= 60:
        home_blob = combined_net_blob(home_files)
        if "resolveLightHeroWaveformAccent" in home_blob or "Welcome" in home_blob or "previous_queues" in home_blob.lower():
            add_domain(
                78,
                "home_feed",
                "Improvements",
                "Refined Home screens with Welcome headers in Minimal Stream and Neon Studio Deck, light-mode Hero Spotlight theme-tinted waveform, sharper Recently Played artwork, sidebar Settings deep links, and a 4-section minimum",
            )
        elif "Trending" in home_blob or "heroAccent" in home_blob or "heroTitleColor" in home_blob:
            add_domain(
                66,
                "home_feed",
                "Improvements",
                "Refined Home feed visual contrast across Dark and Light themes and updated activity trend indicators",
            )

    # Explicit net-new UI markers ONLY when truly new (+ lines and NOT - lines)
    if is_net_added_marker("Why is it locked", bottom_nav_files) or is_net_added_marker(
        "jam_locked_reason_dialog", bottom_nav_files
    ):
        add_domain(
            64,
            "bottom_nav",
            "Improvements",
            'Hid and locked the Off-Grid Jam tab in bottom bar reordering until sign-in, with a "Why is it locked?" guide',
        )

    if is_net_added_marker("NEW_MUSIC_MIX", home_files + settings_files):
        add_domain(
            65,
            "home_feed",
            "Highlights",
            'Added "Suggestions" (New Music Mix) section to the Home feed with one-tap refresh',
        )

    # Newly added Settings entries (not moved/renamed)
    settings_search_files = find_files(summaries, "SettingsScreen.kt", "SettingsTabRoute.kt")
    if settings_search_files:
        rem_settings = combined_removed_blob(settings_search_files)
        removed_titles = {
            m.group(1).strip().lower()
            for m in re.finditer(r'title\s*=\s*"([^"]{4,75})"', rem_settings)
        }
        net_settings = combined_net_blob(settings_search_files)
        for m in re.finditer(r'SettingsSearchEntry\([^)]*title\s*=\s*"([^"]{4,75})"', net_settings):
            title = strip_emojis(m.group(1)).strip()
            low = title.lower()
            if not title or low in removed_titles:
                continue
            if "voice boost" in low or "double tone" in low or "dual tone" in low:
                continue  # Already covered cleanly above
            add_domain(
                80,
                f"setting_{low[:24]}",
                "Highlights",
                f'Added "{title}" option in Settings',
            )

    # Any newly added file in EXACT_NEW_FILE_FEATURES not yet emitted
    already_domains = {d for _, d, _, _ in synthesized}
    for f in summaries.values():
        if f.is_new and f.basename in EXACT_NEW_FILE_FEATURES:
            dom, bucket, desc = EXACT_NEW_FILE_FEATURES[f.basename]
            if dom not in already_domains:
                add_domain(85, dom, bucket, desc)
                already_domains.add(dom)

    return synthesized, covered_domains


DOMAIN_COVERAGE_KEYWORDS: Dict[str, Tuple[str, ...]] = {
    "cast": (
        "cast", "chromecast", "hls", "tv frame", "codec", "cache eviction",
        "media session", "mediasession", "stall", "pre-buffering", "prefetch",
        "prewarm", "seek hint", "stream url", "stream caching", "streaming links",
        "fresh segments", "re-playing tracks", "replay", "nonce", "tv screen",
        "branding", "idle wave", "upcoming track", "cast sessions",
        "connection health", "http activity", "faster track seeking",
        "vod transition", "artwork resolution",
    ),
    "voice_boost": ("voice boost", "vocals"),
    "double_tone": ("double-tone", "double tone", "dual-tone", "dual tone", "gradient look"),
    "sync_safety": (
        "cloud backup", "auto-backup", "auto backup", "sign-in", "sync workflow",
        "sync processes", "sync conflict", "sync decision", "isnewuser", "first-time sign-in",
        "onboarding", "overwrite", "paused or skipped",
    ),
    "share_card": ("share card", "share dialog", "custom message", "bottom message", "stats card"),
    "story_wrap": ("story wrap", "wrapped", "story slide"),
    "stats": ("listening stats", "listening chart", "time-of-day"),
    "sleep_timer": ("sleep timer", "track count", "final-track"),
    "playlists": ("smart playlist", "playlist metadata", "playlist name", "add to playlist"),
    "adaptive_layout": ("adaptive layout", "adaptive dialog", "adaptive scaling", "ui components"),
    "onboarding": ("onboarding",),
    "jam": ("jam ", "offgrid jam", "clock calibration", "drift", "library matching", "expired cloud"),
    "playback": ("crossfade", "playback manager", "playback engine", "loudness", "normaliz", "sonic", "stale uri"),
    "widgets": ("widget",),
    "update_dialog": ("update notes", "recent releases", "update dialog", "changelog"),
    "previous_queues": ("previous queue", "queue a-d", "queues a-d"),
    "cast_dual_volume": ("dual cast volume", "cast volume", "remote volume"),
    "external_audio": ("external audio",),
    "theme_schedule": ("theme schedule", "schedule picker", "12h/24h"),
    "onboarding_intro": ("onboarding", "launch intro"),
    "artist_grouping": ("artist grouping", "masstamilan", "acronym", "artist normalization", "local sync", "artist about"),
    "normalize_alerts": ("normalize alert", "normalize audio"),
    "now_playing_polish": ("now playing", "idle icon", "vinyl light mode", "keep-awake", "keep awake", "centered lyric", "single centered lyric", "space budget", "volume-first"),
    "playlist_actions": ("play next", "add to queue", "add-song position"),
    "sonic_studio": ("sonic studio", "dna", "a-b repeat"),
    "equalizer_ui": ("equalizer", "eq ui"),
    "search_perf": ("search", "keyboard lag", "artists filter"),
    "tag_editor": ("tag editor", "online covers", "ime collapse"),
    "drag_reorder": ("drag", "reorder", "turbo drag"),
    "lyrics_controls": ("auto-fetch lyrics", "transcribe", "translate", "lyrics gating"),
    "default_settings": ("default settings", "database storage tier", "ignore audio duration", "max song duration"),
}


def commit_note_covered_by_domain(note_text: str, covered_domains: Set[str], raw_text: str = "") -> bool:
    combined = f"{note_text} {raw_text}".lower()
    for dom in covered_domains:
        kws = DOMAIN_COVERAGE_KEYWORDS.get(dom, ())
        if any(kw in combined for kw in kws):
            return True
    return False


def collect_novel_commit_items(
    base_ref: str,
    covered_domains: Set[str],
    existing_texts: List[str],
) -> List[Tuple[int, str, str, str]]:
    """
    Collects genuine commit-level notes for changes NOT already summarized by
    synthesize_domain_notes(), keeping future releases accurate even for brand-new features.
    """
    raw_items = _collect_commit_notes_with_raw(base_ref)
    kept: List[Tuple[int, str, str, str]] = []
    seen = list(existing_texts)

    for bucket, text, raw_src in raw_items:
        if is_internal_repo_only_note(text):
            continue
        if commit_note_covered_by_domain(text, covered_domains, raw_src):
            continue
        if is_similar_entry(text, seen):
            continue
        # Skip overly vague umbrella subjects when concrete domain notes already exist
        low = text.lower()
        if covered_domains and re.match(
            r"^(?:updated|improved|refined)\s+(?:ui components|ui and styling|styling|playback and sync|minor)\b",
            low,
        ):
            continue
        seen.append(text)
        priority = 72 if bucket in ("Highlights", "Fixes") else 60
        kept.append((priority, "commit", bucket, text))

    return kept


def format_balanced_markdown(
    prioritized_items: List[Tuple[int, str, str, str]],
    max_total: int = MAX_TOTAL_BULLETS,
    max_per_section: int = MAX_PER_SECTION,
) -> str:
    """
    Ranks items within Highlights, Improvements, and Fixes by impact priority and
    allocates balanced slots across applicable sections so no single feature or
    section crowds out other important updates.
    """
    buckets: Dict[str, List[Tuple[int, str]]] = {
        "Highlights": [],
        "Improvements": [],
        "Fixes": [],
    }
    seen_texts: List[str] = []

    # First sort descending by priority so the highest-impact entries win deduplication
    sorted_candidates = sorted(prioritized_items, key=lambda x: x[0], reverse=True)
    for priority, _dom, bucket, text in sorted_candidates:
        target = bucket if bucket in buckets else "Improvements"
        clean = text.strip().rstrip(".")
        if not clean or is_similar_entry(clean, seen_texts):
            continue
        seen_texts.append(clean)
        buckets[target].append((priority, clean))

    # Select balanced items in round-robin passes across (Highlights, Improvements, Fixes)
    # ordered by highest priority inside each section.
    selected: Dict[str, List[str]] = {"Highlights": [], "Improvements": [], "Fixes": []}
    total_selected = 0
    order = ("Highlights", "Fixes", "Improvements")

    idx_by_bucket = {k: 0 for k in order}
    while total_selected < max_total:
        progressed = False
        for sec in order:
            if total_selected >= max_total:
                break
            idx = idx_by_bucket[sec]
            if idx < len(buckets[sec]) and len(selected[sec]) < max_per_section:
                selected[sec].append(buckets[sec][idx][1])
                idx_by_bucket[sec] = idx + 1
                total_selected += 1
                progressed = True
        if not progressed:
            break

    sections: List[str] = []
    for heading in ("Highlights", "Improvements", "Fixes"):
        entries = selected[heading]
        if entries:
            lines = [f"### {heading}"] + [f"- {entry}" for entry in entries]
            sections.append("\n".join(lines))

    if not sections:
        return "### Improvements\n- Improved playback stability, casting reliability, and overall interface polish"

    return "\n\n".join(sections)


def collect_diff_code_highlights(base_ref: str, changed_files: List[Tuple[str, str]]) -> str:
    """
    Builds a balanced multi-file excerpt of the highest-impact production code changes
    between base_ref..HEAD for Gemini, sorted by churn descending so large UI/audio/sync
    updates are never starved by earlier alphabetical files.
    """
    if not base_ref:
        return ""

    _, line_counts = get_diff_stats(base_ref)
    prod_paths = [
        path
        for _, path in changed_files
        if path.startswith("app/src/main/java/") and path.endswith(".kt")
    ]
    if not prod_paths:
        return ""

    status_map = {path: st for st, path in changed_files}
    prod_paths.sort(
        key=lambda p: (1 if status_map.get(p, "").startswith("A") else 0, line_counts.get(p, 0)),
        reverse=True,
    )
    selected_paths = prod_paths[:28]

    kept_chunks: List[str] = []
    total_budget = 7500
    per_file_budget = 340

    for path in selected_paths:
        diff_text = run_git("diff", "-U0", f"{base_ref}..HEAD", "--", path)
        if not diff_text:
            continue
        file_lines = [path]
        used = len(path) + 1
        for line in diff_text.splitlines():
            if line.startswith("+") and not line.startswith("+++"):
                stripped = line[1:].strip()
                if len(stripped) >= 6 and not TRIVIAL_DIFF_LINE_RE.match(stripped):
                    snippet = f"+ {stripped[:130]}"
                    if used + len(snippet) + 1 > per_file_budget:
                        break
                    file_lines.append(snippet)
                    used += len(snippet) + 1
        if len(file_lines) > 1:
            chunk = "\n".join(file_lines)
            if sum(len(c) + 1 for c in kept_chunks) + len(chunk) > total_budget:
                break
            kept_chunks.append(chunk)

    return "\n".join(kept_chunks)


def try_gemini_summary(
    base_ref: str,
    domain_items: List[Tuple[str, str]],
    commit_notes: List[Tuple[str, str]],
    changed_files: List[Tuple[str, str]],
    line_counts: Dict[str, int],
    diff_excerpt: str = "",
) -> Optional[str]:
    """
    Optionally uses Gemini (when GEMINI_API_KEY is configured in CI secrets) to write
    polished, cohesive, high-level user-facing notes covering every meaningful area
    from base_ref..HEAD. Falls back cleanly on missing key or API error.
    """
    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    if not api_key:
        return None

    prod_files_sorted = sorted(
        [(st, p, line_counts.get(p, 0)) for st, p in changed_files if p.startswith("app/src/main/")],
        key=lambda x: (1 if x[0].startswith("A") else 0, x[2]),
        reverse=True,
    )
    prod_file_lines = [f"{st} ({cnt} lines) {p}" for st, p, cnt in prod_files_sorted[:45]]

    synthesized_lines = [f"- [{b}] {t}" for b, t in domain_items]
    commit_lines = [
        f"- [{b}] {t}"
        for b, t in commit_notes
        if not is_internal_repo_only_note(t)
    ][:25]

    if not synthesized_lines and not commit_lines and not prod_file_lines:
        return None

    excerpt_block = f"\n\nKey code additions ({base_ref or 'previous'}..HEAD):\n{diff_excerpt}" if diff_excerpt else ""
    prompt = (
        "You are writing the public user-facing What's New changelog for OffGrid Music (an Android music player).\n"
        f"Summarize ALL meaningful user-facing updates from {base_ref or 'previous release'} to this release.\n\n"
        "Strict rules:\n"
        "- Write HIGH-LEVEL, natural English for music listeners (explain what users gain or what feels better).\n"
        "- NEVER mention internal class names, file names, variable names, or low-level jargon "
        "(e.g., never say CastTvFrameRenderer, MainActivity, CastManager, HLS, nonce, URL busting, Async, ViewModel).\n"
        "- Group/merge related multi-commit work (e.g. multiple Google Cast improvements or fixes) into 1-2 crisp high-level bullets per topic.\n"
        "- Cover EVERY major feature, UI upgrade, audio/sync/cast improvement, and bug fix evenly across the entire change summary "
        "(do not over-focus on only the newest commits and skip earlier big UI/audio/safety upgrades).\n"
        "- Ignore CI scripts, branch management, README edits, and unit tests.\n"
        "- Group into only applicable Markdown level-3 headings: `### Highlights`, `### Improvements`, `### Fixes`.\n"
        "- Use concise bullets starting with `- ` (10 to 15 bullets total, balanced across sections; no trailing periods needed, no emojis, no hashes).\n"
        "- Only describe features clearly supported by the evidence below.\n\n"
        "High-level features detected across the full diff:\n"
        + ("\n".join(synthesized_lines) if synthesized_lines else "(none)")
        + "\n\nCleaned commit notes:\n"
        + ("\n".join(commit_lines) if commit_lines else "(none)")
        + "\n\nTop changed app files (by impact):\n"
        + "\n".join(prod_file_lines)
        + excerpt_block
    )

    url = (
        "https://generativelanguage.googleapis.com/v1beta/models/"
        f"gemini-2.5-flash:generateContent?key={api_key}"
    )

    def _call_gemini(include_thinking_budget: bool) -> Optional[str]:
        gen_cfg: Dict[str, object] = {"temperature": 0.2, "maxOutputTokens": 1400}
        if include_thinking_budget:
            gen_cfg["thinkingConfig"] = {"thinkingBudget": 0}
        payload = json.dumps(
            {
                "contents": [{"parts": [{"text": prompt}]}],
                "generationConfig": gen_cfg,
            }
        ).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=25) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        candidates = data.get("candidates") or []
        if not candidates:
            return None
        parts = candidates[0].get("content", {}).get("parts") or []
        text = "\n".join(p.get("text", "") for p in parts).strip()
        text = strip_emojis(text)
        text = re.sub(r"^```[a-zA-Z]*\s*", "", text)
        text = re.sub(r"\s*```$", "", text).strip()
        if "- " in text and len(text) >= 40:
            return text
        return None

    for use_thinking in (True, False):
        try:
            res = _call_gemini(use_thinking)
            if res:
                return res
        except urllib.error.HTTPError as exc:
            if use_thinking and exc.code == 400:
                continue
            print(f"Optional Gemini changelog refinement skipped: {exc}", file=sys.stderr)
            break
        except Exception as exc:
            print(f"Optional Gemini changelog refinement skipped: {exc}", file=sys.stderr)
            break
    return None


def fetch_latest_published_release_tag() -> Tuple[Optional[Tuple[int, int, int]], str]:
    """
    Queries GitHub Releases (when GH_TOKEN/GITHUB_TOKEN is set in CI) to find the latest
    actually-published non-draft, non-prerelease semantic release.
    """
    token = (os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or "").strip()
    repo = os.environ.get("GITHUB_REPOSITORY", "").strip()
    if not token or not repo:
        return None, ""

    url = f"https://api.github.com/repos/{repo}/releases?per_page=30"
    req = urllib.request.Request(
        url,
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "OffGrid-Music-ReleaseNotes",
        },
        method="GET",
    )
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                releases = json.loads(resp.read().decode("utf-8"))
            if not isinstance(releases, list):
                return None, ""
            published_with_apk: List[Tuple[Tuple[int, int, int], str]] = []
            published_any: List[Tuple[Tuple[int, int, int], str]] = []
            for rel in releases:
                if not isinstance(rel, dict):
                    continue
                if rel.get("draft") or rel.get("prerelease"):
                    continue
                tag = (rel.get("tag_name") or "").strip()
                parsed = parse_semver(tag)
                if not parsed:
                    continue
                published_any.append((parsed, tag))
                assets = rel.get("assets") or []
                has_apk = any(
                    isinstance(a, dict) and str(a.get("name", "")).lower().endswith(".apk")
                    for a in assets
                )
                if has_apk:
                    published_with_apk.append((parsed, tag))

            chosen = published_with_apk if published_with_apk else published_any
            if chosen:
                chosen.sort(key=lambda item: item[0])
                return chosen[-1]
            return None, ""
        except Exception as exc:
            if attempt < 2:
                time.sleep(2)
                continue
            print(f"Note: Could not query published GitHub releases ({exc}); using git tags.", file=sys.stderr)
    return None, ""


def normalize_branch_name(raw_ref: Optional[str] = None) -> str:
    ref = (raw_ref if raw_ref is not None else os.environ.get("GITHUB_REF_NAME", "")).strip()
    if ref.startswith("refs/heads/"):
        ref = ref[len("refs/heads/"):]
    return ref


def is_production_build_context() -> bool:
    """Only pushes/dispatches targeting main or master count as production release builds."""
    event_name = (os.environ.get("GITHUB_EVENT_NAME") or "").strip().lower()
    if event_name == "pull_request":
        return False
    ref_name = normalize_branch_name()
    if ref_name:
        return ref_name in PRODUCTION_BRANCHES
    if (os.environ.get("GITHUB_ACTIONS") or "").strip().lower() == "true":
        return False
    return True


def determine_version_and_base() -> Tuple[str, str, str, str]:
    """
    Returns (next_version_str, version_tag, prev_tag, diff_base_ref).
    """
    floor_ver = (1, 0, 4)
    if os.path.exists("version.properties"):
        with open("version.properties", "r", encoding="utf-8") as fh:
            for line in fh:
                if line.strip().startswith("VERSION_NAME="):
                    parsed = parse_semver(line.split("=", 1)[1])
                    if parsed:
                        floor_ver = parsed

    raw_tags = run_git("tag", "--list").splitlines()
    semver_tags: List[Tuple[Tuple[int, int, int], str]] = []
    for tag in raw_tags:
        parsed = parse_semver(tag)
        if parsed:
            semver_tags.append((parsed, tag.strip()))

    semver_tags.sort(key=lambda item: item[0])
    highest_ver = floor_ver
    prev_tag = ""

    published_ver, published_tag = fetch_latest_published_release_tag()
    if published_ver is not None and published_ver >= floor_ver:
        highest_ver = published_ver
        prev_tag = published_tag
    elif semver_tags and semver_tags[-1][0] >= floor_ver:
        highest_ver, prev_tag = semver_tags[-1]

    if prev_tag and not git_ref_exists(prev_tag):
        run_git("fetch", "--tags", "--force", "origin")

    head_sha = git_rev_parse("HEAD")
    diff_base_ref = ""
    if prev_tag and git_ref_exists(prev_tag) and git_rev_parse(prev_tag) != head_sha:
        diff_base_ref = prev_tag
    elif len(semver_tags) >= 2 and git_ref_exists(semver_tags[-2][1]):
        diff_base_ref = semver_tags[-2][1]
    elif git_ref_exists("latest") and git_rev_parse("latest") != head_sha:
        diff_base_ref = "latest"
    elif git_ref_exists("HEAD~1"):
        diff_base_ref = "HEAD~1"

    is_prod = is_production_build_context()
    event_name = (os.environ.get("GITHUB_EVENT_NAME") or "").strip().lower()
    ref_name = normalize_branch_name()
    explicit = os.environ.get("INPUT_EXPLICIT_VERSION", "").strip().lstrip("vV")
    bump_type = os.environ.get("INPUT_BUMP_TYPE", "").strip().lower()
    range_commits_msg = (
        run_git("log", f"{diff_base_ref}..HEAD", "--pretty=%B")
        if diff_base_ref
        else run_git("log", "-1", "--pretty=%B")
    )
    msg_lower = range_commits_msg.lower()

    if is_prod:
        explicit_parsed = parse_semver(explicit) if explicit else None
        if explicit_parsed:
            next_ver = explicit_parsed
        else:
            major, minor, patch = highest_ver
            if bump_type == "major" or "[major]" in msg_lower or "breaking change" in msg_lower:
                next_ver = (major + 1, 0, 0)
            elif bump_type == "minor" or "[minor]" in msg_lower:
                next_ver = (major, minor + 1, 0)
            else:
                next_ver = (major, minor, patch + 1)

        next_version_str = f"{next_ver[0]}.{next_ver[1]}.{next_ver[2]}"
        version_tag = f"v{next_version_str}"
    else:
        major, minor, patch = highest_ver
        run_number = re.sub(r"[^0-9]", "", (os.environ.get("GITHUB_RUN_NUMBER") or "0").strip()) or "0"
        if event_name == "pull_request":
            channel_label = "dev"
        else:
            slug = re.sub(r"[^a-z0-9]+", "-", ref_name.lower()).strip("-")
            channel_label = "test" if slug in ("", "test") else f"test-{slug}"
        next_version_str = f"{major}.{minor}.{patch}-{channel_label}.{run_number}"
        version_tag = f"v{next_version_str}"

    return next_version_str, version_tag, prev_tag, diff_base_ref


def generate_notes_for_range(diff_base_ref: str, allow_gemini: bool = False) -> str:
    """
    Computes the final high-level release notes Markdown for `diff_base_ref..HEAD`.
    Exposed as a pure helper for easy local testing across any commit range.
    """
    changed_files, add_del_counts = get_detailed_diff_stats(diff_base_ref)
    line_counts = {p: a + d for p, (a, d) in add_del_counts.items()}
    summaries = analyze_prod_diffs(diff_base_ref, changed_files, add_del_counts)

    raw_commit_log = "\n".join(f"{s}\n{b}" for s, b in collect_commit_entries(diff_base_ref)).lower()

    domain_prioritized, covered_domains = synthesize_domain_notes(summaries, raw_commit_log)
    domain_texts = [text for _, _, _, text in domain_prioritized]
    novel_commit_prioritized = collect_novel_commit_items(diff_base_ref, covered_domains, domain_texts)

    all_prioritized = domain_prioritized + novel_commit_prioritized
    if not all_prioritized:
        # Fallback to cleaned commit notes if no production Kotlin diffs matched
        for b, t in collect_commit_notes(diff_base_ref):
            all_prioritized.append((55, "commit", b, t))

    domain_pairs = [(b, t) for _, _, b, t in sorted(domain_prioritized, key=lambda x: x[0], reverse=True)]
    commit_notes = collect_commit_notes(diff_base_ref)
    diff_excerpt = collect_diff_code_highlights(diff_base_ref, changed_files) if allow_gemini else ""

    gemini_markdown = (
        try_gemini_summary(diff_base_ref, domain_pairs, commit_notes, changed_files, line_counts, diff_excerpt)
        if allow_gemini
        else None
    )
    return gemini_markdown if gemini_markdown else format_balanced_markdown(all_prioritized)


def main() -> int:
    is_prod = is_production_build_context()
    next_version_str, version_tag, prev_tag, diff_base_ref = determine_version_and_base()

    final_markdown = generate_notes_for_range(diff_base_ref, allow_gemini=is_prod)

    output_path = os.environ.get("RELEASE_NOTES_OUTPUT", "plain_release_changes.md")
    with open(output_path, "w", encoding="utf-8") as fh:
        fh.write(final_markdown.strip() + "\n")

    github_env = os.environ.get("GITHUB_ENV", "").strip()
    if github_env:
        with open(github_env, "a", encoding="utf-8") as env_file:
            env_file.write(f"NEXT_VERSION={next_version_str}\n")
            env_file.write(f"VERSION_TAG={version_tag}\n")
            env_file.write(f"PREVIOUS_TAG={prev_tag}\n")
            env_file.write(f"IS_PRODUCTION_RELEASE={'true' if is_prod else 'false'}\n")

    channel_desc = "production" if is_prod else "non-production/test (version anchored)"
    print(
        f"Computed {channel_desc} version: {next_version_str} "
        f"(tag: {version_tag}, previous: {prev_tag or 'none'}, diff_base: {diff_base_ref or 'none'})"
    )
    print("Generated release changes:")
    print(final_markdown)
    return 0


if __name__ == "__main__":
    sys.exit(main())
