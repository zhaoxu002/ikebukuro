"""Offline field-level matching. No provider access. Input maps case ID to a list of knowledge points."""
import json
import sys
from pathlib import Path

cases = json.loads((Path(__file__).resolve().parents[1] / "fixtures/extraction.json").read_text())


def evaluate(predictions):
    if not isinstance(predictions, dict) or set(predictions) - {c["id"] for c in cases}:
        raise ValueError("Expected a mapping keyed by fixture ID")
    correct = expected = predicted = grounded = 0
    missed = []
    for case in cases:
        points = predictions.get(case["id"], [])
        if not isinstance(points, list) or any(not isinstance(p, dict) for p in points):
            raise ValueError(case["id"])
        predicted += len(points)
        available = [p for p in points if isinstance(p.get("quote"), str)
                     and p["quote"].strip() and p["quote"] in case["text"]]
        grounded += len(available)
        for fact in case["expected"]:
            expected += 1
            match = next((p for p in available if all(p.get(k) == v for k, v in fact.items())), None)
            if match is not None:
                correct += 1
                available.remove(match)
            else:
                missed.append((case["id"], fact))
    return {"expected": expected, "predicted": predicted, "matched": correct, "matched_quote": grounded,
            "precision": correct / predicted if predicted else 0, "recall": correct / expected, "missed": missed}


if __name__ == "__main__":
    if len(sys.argv) == 2:
        print(json.dumps(evaluate(json.loads(Path(sys.argv[1]).read_text())), ensure_ascii=False, indent=2))
    else:
        assert len({c["id"] for c in cases}) == len(cases) == 20
        reference = {c["id"]: [dict(fact, quote=c["text"]) for fact in c["expected"]] for c in cases}
        assert evaluate(reference)["recall"] == 1
        reference["approval"][0]["modality"] = "MAY"
        reference["exception"][1]["quote"] = "虚构"
        reference["alias"].append(reference["alias"][0])
        result = evaluate(reference)
        assert result["matched"] == result["expected"] - 2 and result["precision"] < result["recall"]
        print("PASS scorer self-test, 20 synthetic cases,", result["expected"], "reference facts")
