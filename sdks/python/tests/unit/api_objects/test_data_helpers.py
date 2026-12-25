import pydantic

from opik.api_objects import data_helpers


def test_merge_tags_both_none():
    """Test merge_tags with both inputs None."""
    result = data_helpers.merge_tags(None, None)
    assert result is None


def test_merge_tags_existing_none():
    """Test merge_tags with existing tags None."""
    result = data_helpers.merge_tags(None, ["new_tag"])
    assert result == ["new_tag"]


def test_merge_tags_new_none():
    """Test merge_tags with new tags None."""
    result = data_helpers.merge_tags(["existing_tag"], None)
    assert result == ["existing_tag"]


def test_merge_tags_no_duplicates():
    """Test merge_tags with no duplicates."""
    result = data_helpers.merge_tags(["tag1"], ["tag2", "tag3"])
    assert result == ["tag1", "tag2", "tag3"]


def test_merge_tags_with_duplicates():
    """Test merge_tags with duplicates."""
    result = data_helpers.merge_tags(["tag1", "tag2"], ["tag2", "tag3"])
    assert result == ["tag1", "tag2", "tag3"]


def test_merge_tags_empty_lists():
    """Test merge_tags with empty lists."""
    result = data_helpers.merge_tags([], [])
    assert result is None


def test_merge_metadata_both_none():
    """Test merge_metadata with both inputs None."""
    result = data_helpers.merge_metadata(None, None)
    assert result is None


def test_merge_metadata_existing_none():
    """Test merge_metadata with existing metadata None."""
    result = data_helpers.merge_metadata(None, {"key": "value"})
    assert result == {"key": "value"}


def test_merge_metadata_new_none():
    """Test merge_metadata with new metadata None."""
    result = data_helpers.merge_metadata({"key": "value"}, None)
    assert result == {"key": "value"}


def test_merge_metadata_no_conflicts():
    """Test merge_metadata with no key conflicts."""
    result = data_helpers.merge_metadata({"key1": "value1"}, {"key2": "value2"})
    assert result == {"key1": "value1", "key2": "value2"}


def test_merge_metadata_with_conflicts():
    """Test merge_metadata with key conflicts (new values win)."""
    result = data_helpers.merge_metadata(
        {"key": "old_value", "other": "kept"}, {"key": "new_value"}
    )
    assert result == {"key": "new_value", "other": "kept"}


def test_merge_metadata_empty_dicts():
    """Test merge_metadata with empty dictionaries."""
    result = data_helpers.merge_metadata({}, {})
    assert result is None


def test_merge_metadata__with_prompts__caller_metadata_not_modified():
    new_metadata = {"key": "value"}
    prompts = [{"name": "system_prompt"}]

    result = data_helpers.merge_metadata(None, new_metadata, prompts=prompts)

    assert result == {"key": "value", "opik_prompts": prompts}
    assert new_metadata == {"key": "value"}


def test_merge_metadata__pydantic_metadata_with_prompts__merged():
    class Metadata(pydantic.BaseModel):
        key: str = "value"

    prompts = [{"name": "system_prompt"}]

    result = data_helpers.merge_metadata(
        {"existing": "kept"}, Metadata(), prompts=prompts
    )

    assert result == {"existing": "kept", "key": "value", "opik_prompts": prompts}


def test_merge_metadata__caller_mutates_nested_dict_after_merge__result_keeps_original_values():
    new_metadata = {"retrieval": {"top_k": 1}}

    result = data_helpers.merge_metadata(None, new_metadata)

    new_metadata["retrieval"]["top_k"] = 99
    new_metadata["extra"] = True

    assert result == {"retrieval": {"top_k": 1}}
    assert result is not new_metadata
    assert result["retrieval"] is not new_metadata["retrieval"]
