from typing import Dict, Any, Optional, Set, NamedTuple, List, Union

from . import langchain_usage


class LSMetadata(NamedTuple):
    model: str
    provider: str
    model_type: str


def try_get_token_usage(
    run_dict: Dict[str, Any],
) -> Optional[langchain_usage.LangChainUsage]:
    if (usage := try_get_streaming_token_usage(run_dict)) is not None:
        return usage

    # try generation_info
    try:
        usage_metadata = run_dict["outputs"]["generations"][-1][-1]["generation_info"][
            "usage_metadata"
        ]
    except (IndexError, KeyError, TypeError):
        return None

    return langchain_usage.LangChainUsage.from_original_usage_dict(usage_metadata)


def try_get_streaming_token_usage(
    run_dict: Dict[str, Any],
) -> Optional[langchain_usage.LangChainUsage]:
    try:
        last_gen = run_dict["outputs"]["generations"][-1][-1]
    except (IndexError, KeyError, TypeError):
        return None

    if "message" not in last_gen:
        return None

    message = last_gen["message"]
    # usage_metadata can live directly on message or nested under message["kwargs"]
    usage_metadata = message.get("usage_metadata") or (message.get("kwargs") or {}).get(
        "usage_metadata"
    )

    if usage_metadata is not None:
        return langchain_usage.LangChainUsage.from_original_usage_dict(usage_metadata)

    return None


def try_get_ls_metadata(run_dict: Dict[str, Any]) -> Optional[LSMetadata]:
    extra = run_dict.get("extra")
    if not isinstance(extra, dict):
        return None
    if metadata := extra.get("metadata"):
        model = metadata.get("ls_model_name")
        provider = metadata.get("ls_provider")
        model_type = metadata.get("ls_model_type")
        return LSMetadata(model=model, provider=provider, model_type=model_type)

    return None


def try_to_get_usage_by_search(
    run_dict: Dict[str, Any], candidate_keys: Optional[Set[str]]
) -> Optional[Union[Dict[str, Any], langchain_usage.LangChainUsage]]:
    """
    Attempts to extract usage data from the outputs of the given run dictionary.

    This function updates the provided set of candidate keys with additional
    keys specific to LangChain usage. It then searches for token usage data
    within the run outputs using the updated set of keys. If the usage
    data conforms to the LangChain usage format, it converts it accordingly.
    Otherwise, it simply returns the found usage dictionary if available.

    The run inputs are not searched: the messages of previous turns carry the usage
    of their own LLM calls.

    Args:
        run_dict: Run dictionary with outputs potentially containing usage data.
        candidate_keys: Set of keys to consider when extracting usage
            information. Additional LangChain-specific keys are added to this set
            or will be used if not provided.

    Returns:
        Extracted usage data. Returns a LangChainUsage object if the data matches
        LangChain usage format. Otherwise, returns a plain dictionary with the usage data,
        or None if no usage data is found.
    """
    if candidate_keys is None:
        all_keys_should_match = True
        candidate_keys = set()
    else:
        all_keys_should_match = False
    candidate_keys.update(langchain_usage.LANGCHAIN_USAGE_KEYS)

    usage_dict = find_token_usage_dict(
        run_dict.get("outputs") or {}, candidate_keys, all_keys_should_match
    )
    if usage_dict is None:
        return None

    if langchain_usage.is_langchain_usage(usage_dict):
        return langchain_usage.LangChainUsage.from_original_usage_dict(usage_dict)

    return usage_dict


def find_token_usage_dict(
    data: Union[Dict[str, Any], List[Any]],
    candidate_keys: Set[str],
    all_keys_should_match: bool,
) -> Optional[Dict[str, Any]]:
    """
    Find the first dictionary containing any of the specified candidate keys within a nested data structure.

    The function recursively traverses through the given nested data structure, which
    can be a dictionary, list, or tuple. It searches for the first dictionary
    that includes one or more keys from the specified candidate keys and returns it.
    If no such dictionary is found, the function returns None.

    Searches in reverse order to prioritize more recent data (e.g., in multi-turn conversations,
    the most recent turn's usage data comes last in the structure).

    Args:
        all_keys_should_match: if True, all candidate keys must be present in the dictionary.
        data: A nested data structure containing dictionaries, lists, or tuples to search through.
        candidate_keys: A set of strings representing the keys to look for in the dictionaries.

    Returns:
        The first dictionary as a `dict` that contains at least one of the candidate keys.
        Returns None if no such dictionary is found.
    """
    # Handle dictionary case
    if isinstance(data, dict):
        # Check if the current dictionary contains any or all of the candidate keys
        matched_keys = candidate_keys.intersection(data.keys())
        if all_keys_should_match and len(matched_keys) == len(candidate_keys):
            return data
        elif not all_keys_should_match and len(matched_keys) > 0:
            return data

        # Recursively search through dictionary values in reverse order
        for value in list(data.values())[::-1]:
            result = find_token_usage_dict(value, candidate_keys, all_keys_should_match)
            if result is not None:
                return result

    # Handle list and tuple cases - search in reverse order
    elif isinstance(data, (list, tuple)):
        for item in reversed(data):
            result = find_token_usage_dict(item, candidate_keys, all_keys_should_match)
            if result is not None:
                return result

    # If data is neither dict, list, nor tuple, or no token usage found
    return None
