"""Future long-term memory port. No persistence, SQL, network or coach dependency."""

from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol, runtime_checkable
from uuid import UUID

VERSION = 1


@dataclass(frozen=True)
class Scope:
    owner_id: int
    purpose: Literal["coach", "planning"]

    def __post_init__(self):
        if (
            type(self.owner_id) is not int
            or self.owner_id <= 0
            or self.purpose not in ("coach", "planning")
        ):
            raise ValueError("Invalid scope")


@dataclass(frozen=True)
class Memory:
    scope: Scope
    key: str
    value: str
    approval_id: UUID
    expires_at: datetime


@runtime_checkable
class MemoryPort(Protocol):
    """Approval IDs must reference an independently verified owner decision."""

    def recall(self, scope: Scope, *, limit: int = 5) -> tuple[Memory, ...]: ...
    def remember(
        self, scope: Scope, *, key: str, value: str, approval_id: UUID | None
    ) -> Memory: ...
    def forget(self, scope: Scope, *, key: str, approval_id: UUID | None) -> None: ...


class DisabledMemory:
    """Deny even approved writes until storage, retention and consent are implemented."""

    enabled = False

    def recall(self, scope: Scope, *, limit: int = 5) -> tuple[Memory, ...]:
        if type(limit) is not int or not 1 <= limit <= 20:
            raise ValueError("Limit outside the memory contract")
        return ()

    def remember(
        self, scope: Scope, *, key: str, value: str, approval_id: UUID | None
    ) -> Memory:
        raise PermissionError("Long-term memory disabled")

    def forget(self, scope: Scope, *, key: str, approval_id: UUID | None) -> None:
        raise PermissionError("Long-term memory disabled")
