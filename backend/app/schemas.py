from datetime import UTC, date, datetime
from typing import Annotated, Literal
from uuid import UUID
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import (
    AfterValidator,
    BaseModel,
    ConfigDict,
    Field,
    field_validator,
    model_validator,
)


class Strict(BaseModel):
    model_config = ConfigDict(
        extra="forbid", strict=True, allow_inf_nan=False, str_max_length=10000
    )

    @field_validator("*")
    @classmethod
    def no_nul(cls, value):
        if isinstance(value, str) and "\0" in value:
            raise ValueError("NUL is not supported")
        return value


def canonical_uuid(value: str):
    return str(UUID(value))


def valid_date(value: str):
    if date.fromisoformat(value).isoformat() != value:
        raise ValueError("Expected yyyy-MM-dd")
    return value


def zone(value: str):
    try:
        return ZoneInfo(value)
    except (ZoneInfoNotFoundError, OSError, UnicodeError) as exc:
        raise ValueError("Invalid timezone") from exc


def instant(data: dict):
    if not data.get("measuredTime"):
        return None
    local = datetime.fromisoformat(data["date"] + "T" + data["measuredTime"])
    tz = zone(data["timezone"])
    try:
        utc = local.replace(tzinfo=tz).astimezone(UTC)
        if utc.astimezone(tz).replace(tzinfo=None) != local:
            raise ValueError("Nonexistent local time")
        return utc
    except OverflowError as exc:
        raise ValueError("Invalid instant") from exc


Id = Annotated[
    str, Field(json_schema_extra={"format": "uuid"}), AfterValidator(canonical_uuid)
]
Name = Annotated[str, Field(max_length=200, pattern=r"\S")]
Text = Annotated[str, Field(max_length=200)]
Value = Annotated[float, Field(ge=0, le=1e9)]
Sets = Annotated[int, Field(ge=1, le=500)]
Reps = Annotated[int, Field(ge=1, le=10000)]
RPE = Annotated[float, Field(ge=0, le=10)]
Version = Annotated[int, Field(ge=0, le=2**63 - 2)]


class Entry(Strict):
    name: Name
    date: Annotated[str, AfterValidator(valid_date)]
    timezone: Text
    measuredTime: str | None = Field(
        default=None, pattern=r"^([01][0-9]|2[0-3]):[0-5][0-9]$"
    )
    source: Name = "手动记录"
    notes: str = ""
    amount: Value | None = None
    # Older Entry serializers include default measure and meal even when unused.
    measure: Text = "体重"
    meal: Text = ""

    @model_validator(mode="after")
    def valid_timestamp(self):
        zone(self.timezone)
        instant(self.model_dump())
        return self


class Health(Entry):
    amount: Value
    measure: Literal[
        "体重",
        "体脂率",
        "腰围",
        "胸围",
        "臀围",
        "上臂围",
        "大腿围",
        "瘦体重",
        "步数",
        "睡眠时长",
        "静息心率",
        "心率",
        "血氧饱和度",
        "心率变异性",
    ]

    @model_validator(mode="after")
    def valid_amount(self):
        if self.measure in ("体脂率", "血氧饱和度") and self.amount > 100:
            raise ValueError("Invalid percentage")
        if self.measure == "步数" and not self.amount.is_integer():
            raise ValueError("Expected whole steps")
        if self.measure == "睡眠时长" and self.amount > 24:
            raise ValueError("Invalid duration")
        if (
            self.measure
            in (
                "体重",
                "瘦体重",
                "静息心率",
                "心率",
                "腰围",
                "胸围",
                "臀围",
                "上臂围",
                "大腿围",
            )
            and self.amount == 0
        ):
            raise ValueError("Expected positive value")
        return self


class Detail(Strict):
    weight: Value
    reps: Reps
    rpe: RPE | None = None


class Workout(Entry):
    sets: Sets | None = None
    reps: Reps | None = None
    rpe: RPE | None = None
    setDetails: list[Detail] = Field(default_factory=list, max_length=500)
    sessionId: Id | None = None
    duration: float | None = Field(default=None, gt=0, le=1e6)
    distance: Value | None = None
    burn: Value | None = None

    @model_validator(mode="after")
    def valid_workout(self):
        if self.setDetails:
            if self.sets is not None and self.sets != len(self.setDetails):
                raise ValueError("Invalid set count")
        elif self.sets is None and self.reps is None:
            if self.duration is None:
                raise ValueError("Missing duration")
        elif self.sets is None or self.reps is None:
            raise ValueError("Incomplete sets")
        return self


# Triples always use [lower, reference, upper]. They are immutable snapshots
# embedded in a single nutrition record, never independent diary entries.
Estimate = Annotated[list[Value], Field(min_length=3, max_length=3)]


class NutrientRanges(Strict):
    amount: Estimate
    protein: Estimate
    carbs: Estimate
    fat: Estimate

    @field_validator("*")
    @classmethod
    def ordered(cls, values):
        if not values[0] <= values[1] <= values[2]:
            raise ValueError("Invalid nutrient bounds")
        return values


class MealItem(Strict):
    name: Annotated[str, Field(min_length=1, max_length=64, pattern=r"\S")]
    foodId: Annotated[str, Field(pattern=r"^[A-Z0-9]{1,20}$")] | None = None
    portion: Annotated[str, Field(min_length=1, max_length=96)] | None = None
    originalName: Annotated[str, Field(min_length=1, max_length=32)] | None = None
    originalGrams: Annotated[float, Field(gt=0, le=10000)] | None = None
    confidence: Literal["high", "medium", "low"] | None = None
    basis: Literal["photo", "adjusted", "weighed", "unknown"]
    grams: Estimate | None = None
    ranges: NutrientRanges | None = None

    @model_validator(mode="after")
    def check_item(self):
        matched = self.foodId is not None
        if matched != (self.ranges is not None) or matched != (
            self.portion is not None
        ):
            raise ValueError("Missing food match")
        if (self.grams is None) != (self.basis == "unknown"):
            raise ValueError("Missing weight")
        if self.grams is None:
            if matched:
                raise ValueError("Cannot calculate an unknown portion")
            return self
        lo, ref, hi = self.grams
        if not 0 < lo <= ref <= hi <= 10000:
            raise ValueError("Invalid weight")
        if self.basis == "photo" and self.originalGrams != ref:
            raise ValueError("Changed photo weight")
        if self.basis == "weighed" and lo != hi:
            raise ValueError("Weighed mass must be fixed")
        if self.ranges:
            for values in self.ranges.model_dump().values():
                if lo == hi and values[0] != values[2]:
                    raise ValueError("Fixed portion has inconsistent nutrients")
        return self


class FoodDetail(Strict):
    v: Literal[1]
    items: list[MealItem] = Field(min_length=1, max_length=32)
    complete: bool
    manualTotals: bool
    ranges: NutrientRanges | None = None

    @model_validator(mode="after")
    def check_totals(self):
        matched = [item.ranges for item in self.items if item.ranges is not None]
        if self.complete != (len(matched) == len(self.items)):
            raise ValueError("Incorrect completeness")
        if self.complete != (self.ranges is not None):
            raise ValueError("Partial meals have no whole-meal range")
        if self.ranges:
            # Each item and the unrounded sum round separately to tenths.
            tolerance = (len(matched) + 1) * 0.05 + 1e-8
            for key, totals in self.ranges.model_dump().items():
                for i, total in enumerate(totals):
                    if (
                        abs(total - sum(getattr(row, key)[i] for row in matched))
                        > tolerance
                    ):
                        raise ValueError("Inconsistent meal sum")
        return self


class Nutrition(Entry):
    protein: Value | None = None
    carbs: Value | None = None
    fat: Value | None = None
    foodDetail: FoodDetail | None = None

    @model_validator(mode="after")
    def check_reference(self):
        detail = self.foodDetail
        if detail and not detail.manualTotals:
            for key in ("amount", "protein", "carbs", "fat"):
                expected = getattr(detail.ranges, key)[1] if detail.ranges else None
                if getattr(self, key) != expected:
                    raise ValueError("Meal reference does not match detail")
        return self


class Profile(Strict):
    name: Text
    height_cm: Text
    birthday: Text
    gender: Text
    work_activity: Text

    @field_validator("birthday")
    @classmethod
    def valid_birthday(cls, value):
        return valid_date(value) if value else value

    @field_validator("height_cm")
    @classmethod
    def valid_height(cls, value):
        if value and not (0 < float(value) <= 400):
            raise ValueError("Invalid height")
        return value


class Goal(Strict):
    goal: str
    adopted_goal: str | None = None


class Exercise(Strict):
    aliases: list[Name] = Field(default_factory=list, max_length=100)
    name: Name
    category: Text = ""
    muscle: Text = ""
    equipment: Text = ""
    notes: str = ""


class PlanExercise(Strict):
    name: Name
    sets: Sets
    reps: Reps
    weight: Value | None = None


class Plan(Strict):
    title: Name
    goal: str
    status: Literal["draft", "active", "archived"]
    exercises: list[PlanExercise] = Field(max_length=500)


SINGLETONS = {
    "profile": "00000000-0000-4000-8000-000000000001",
    "goal": "00000000-0000-4000-8000-000000000002",
}
SCHEMAS = {
    "profile": Profile,
    "goal": Goal,
    "health": Health,
    "nutrition": Nutrition,
    "workout": Workout,
    "exercise": Exercise,
    "plan": Plan,
}
Kind = Literal["profile", "goal", "health", "workout", "nutrition", "exercise", "plan"]


Payload = (
    Profile
    | Health
    | Goal
    | Plan
    | Exercise
    | Workout
    | Nutrition
    | Annotated[dict, Field(max_length=0)]
)


class Mutation(Strict):
    op_id: Id
    id: Id
    kind: Kind
    base_version: Version
    deleted: bool = False
    data: dict = Field(default_factory=dict)

    @field_validator("data", mode="before", json_schema_input_type=Payload)
    @classmethod
    def validate_payload(cls, value, info):
        # Validate by kind but keep the client's JSON verbatim (including omissions).
        kind = info.data.get("kind")
        if kind and value:
            SCHEMAS[kind].model_validate(value)
        return value

    @model_validator(mode="after")
    def validate_record(self):
        if (
            self.kind in SINGLETONS or self.id in SINGLETONS.values()
        ) and self.id != SINGLETONS.get(self.kind):
            raise ValueError("Invalid singleton ID")
        if not self.deleted and not self.data:
            raise ValueError("Missing record")
        return self


class Sync(Strict):
    cursor: Version = 0
    cursor_key: str | None = Field(default=None, pattern="^[0-9a-f]{64}$")
    mutations: list[Mutation] = Field(default_factory=list, max_length=100)


class RecordSnapshot(Strict):
    id: Id
    kind: Kind
    version: Version
    deleted: bool
    data: dict


class Result(Strict):
    op_id: Id
    status: Literal["applied", "conflict"]
    record: RecordSnapshot


class SyncResponse(Strict):
    cursor: Version
    cursor_key: str | None
    has_more: bool
    results: list[Result]
    changes: list[RecordSnapshot]
