"""The images the Compose bundle pins, read from its literal image lines (scripts/check-bundle)."""

from __future__ import annotations

import re
from typing import Iterable, NamedTuple

BUNDLE = "off-deploy-cli/src/main/resources/bundle"

# Dependabot and scripts/check-bundle need the same form.
PIN = re.compile(r"^ *image: ([a-z0-9][a-z0-9._/-]*):([\w][\w.-]*)@(sha256:[0-9a-f]{64})(?: #.*)?$", re.M)

# Repository -> name in the version table, in the table's order.
NAMES = {
    "ghcr.io/open-fitness-framework/off-engine": "OFE (off-engine)",
    "ghcr.io/open-fitness-framework/off-catalogue": "OFC (off-catalogue)",
    "ghcr.io/open-fitness-framework/off-evaluator": "OVA (off-evaluator)",
    "caddy": "Caddy",
    "postgres": "PostgreSQL",
}


class Image(NamedTuple):
    repository: str
    tag: str
    digest: str

    @property
    def reference(self) -> str:
        return f"{self.repository}:{self.tag}@{self.digest}"

    @property
    def name(self) -> str:
        return NAMES.get(self.repository, self.repository)

    @property
    def version(self) -> str:
        """The tag without the name of its base system, e.g. 19.0 for 19.0-alpine."""
        return re.sub(r"-(alpine|noble|bookworm|trixie)[\d.]*$", "", self.tag)


def pinned(files: Iterable[str]) -> dict[str, Image]:
    """Repository -> image, from the texts of the bundle's Compose files, the named services first."""
    found: dict[str, Image] = {}
    for text in files:
        for repository, tag, digest in PIN.findall(text):
            image = Image(repository, tag, digest)
            if found.setdefault(repository, image) != image:
                raise ValueError(f"{repository} is pinned in more than one version")
    if not found:
        raise ValueError("the bundle pins no image")
    order = list(NAMES)
    return dict(
        sorted(found.items(), key=lambda e: (order.index(e[0]) if e[0] in order else len(order), e[0]))
    )
