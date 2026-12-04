"""Assign complete vehicles to reproducible, class-covered splits."""

from collections import defaultdict
from random import Random


TARGET_PERCENT = {"train": 70, "validation": 15, "test": 15}
SEARCH_ATTEMPTS = 64


def split_by_vehicle(records: list[dict], classes: set[str], seed: int) -> dict[str, str]:
    vehicle_classes = defaultdict(set)
    for record in records:
        vehicle_classes[record["vehicle_id"]].add(record["class_id"])

    vehicles_by_class = {
        class_id: {vehicle for vehicle, labels in vehicle_classes.items() if class_id in labels}
        for class_id in sorted(classes)
    }
    insufficient = [label for label, vehicles in vehicles_by_class.items() if len(vehicles) < 3]
    if insufficient:
        counts = ", ".join(f"{label}={len(vehicles_by_class[label])}" for label in insufficient)
        raise ValueError(f"each class needs at least three eligible vehicles: {counts}")
    if len(classes) < 2:
        raise ValueError("diagnostic classification requires at least two eligible classes")

    total = len(vehicle_classes)
    rng = Random(seed)
    best = None
    best_error = None
    for _ in range(SEARCH_ATTEMPTS):
        vehicles = sorted(vehicle_classes)
        rng.shuffle(vehicles)
        splits = list(TARGET_PERCENT)
        rng.shuffle(splits)
        allocation = cover_classes(vehicles, splits, vehicles_by_class, vehicle_classes)
        if allocation is None:
            continue
        groups, remaining = allocation
        for vehicle in remaining:
            split = max(splits, key=lambda name: total * TARGET_PERCENT[name] - len(groups[name]) * 100)
            groups[split].append(vehicle)
        error = sum(abs(len(groups[name]) * 100 - total * TARGET_PERCENT[name]) for name in splits)
        if best_error is None or error < best_error:
            best, best_error = groups, error

    if best is None:
        raise ValueError("no vehicle split with all classes in all three sets was found; review class coverage")
    return {vehicle: split for split, vehicles in best.items() for vehicle in vehicles}


def cover_classes(vehicles, splits, vehicles_by_class, vehicle_classes):
    remaining = dict.fromkeys(vehicles)
    groups = {split: [] for split in splits}
    missing = {split: set(vehicles_by_class) for split in splits}
    class_order = sorted(vehicles_by_class, key=lambda label: len(vehicles_by_class[label]))
    for class_id in class_order:
        for split in splits:
            if class_id not in missing[split]:
                continue
            candidates = (vehicle for vehicle in remaining if vehicle in vehicles_by_class[class_id])
            selected = max(candidates, key=lambda v: len(missing[split] & vehicle_classes[v]), default=None)
            if selected is None:
                return None
            groups[split].append(selected)
            del remaining[selected]
            missing[split].difference_update(vehicle_classes[selected])
    return groups, remaining
