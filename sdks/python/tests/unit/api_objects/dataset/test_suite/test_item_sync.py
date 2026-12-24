from opik.api_objects.dataset.test_suite import item_sync


def test_plan_sync__items_matched_on_data():
    existing = [
        {"id": "same", "data": {"q": "same"}, "assertions": ["a"]},
        {"id": "edited", "data": {"q": "edited"}, "assertions": ["old"]},
        {"id": "removed", "data": {"q": "removed"}, "assertions": []},
    ]
    items = [
        {"data": {"q": "same"}, "assertions": ["a"]},
        {"data": {"q": "edited"}, "assertions": ["new"]},
        {"data": {"q": "added"}},
    ]

    plan = item_sync.plan_sync(existing, items)

    assert plan.added == [{"data": {"q": "added"}}]
    assert plan.edited == [("edited", {"data": {"q": "edited"}, "assertions": ["new"]})]
    assert plan.deleted_ids == ["removed"]


def test_read_sync_file__json_with_utf8_bom__items_parsed(tmp_path):
    sync_file = tmp_path / "suite.json"
    sync_file.write_bytes(b'\xef\xbb\xbf{"items": [{"data": {"q": "hi"}}]}')

    result = item_sync.read_sync_file(sync_file)

    assert result.items == [{"data": {"q": "hi"}}]
