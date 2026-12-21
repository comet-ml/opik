from typing import AbstractSet, Dict, Any, Set, List, Literal

import opik.hooks

from . import messages
from .. import jsonable_encoder
from ..anonymizer import anonymizer


def encode_and_anonymize(
    kwargs_dict: Dict[str, Any],
    fields_to_anonymize: Set[str],
    object_type: Literal["span", "trace"],
    encoded_fields: AbstractSet[str] = frozenset(),
) -> Dict[str, Any]:
    """
    Encodes and anonymizes the data in the given dictionary based on the specified
    fields using registered anonymizers. If no anonymizers are registered, the
    function simply encodes the dictionary without anonymization.

    Args:
        kwargs_dict: The dictionary containing the data to encode
            and anonymize.
        fields_to_anonymize: The set of fields within the dictionary to
            anonymize.
        object_type: A string indicating the type of object ('span' or 'trace')
            that was used to create the kwargs_dict. This is passed to anonymizers
            to provide context about the source object.
        encoded_fields: Fields that are already encoded and are passed through
            as they are.

    Returns:
        A dictionary that has been encoded and, if applicable, anonymized.
    """
    encoded_obj = jsonable_encoder.encode(
        {
            name: value
            for name, value in kwargs_dict.items()
            if name not in encoded_fields
        }
    )
    encoded_obj.update(
        {name: value for name, value in kwargs_dict.items() if name in encoded_fields}
    )
    # check if any anonymizer was registered
    if not opik.hooks.has_anonymizers():
        return encoded_obj

    anonymizers = opik.hooks.get_anonymizers()
    return anonymize_encoded_obj(
        obj=encoded_obj,
        fields_to_anonymize=fields_to_anonymize,
        anonymizers=anonymizers,
        object_type=object_type,
    )


def anonymize_encoded_obj(
    obj: Dict[str, Any],
    fields_to_anonymize: Set[str],
    anonymizers: List[anonymizer.Anonymizer],
    object_type: Literal["span", "trace"],
) -> Dict[str, Any]:
    """
    Anonymizes specified fields in an encoded dictionary using the provided anonymizers.
    This function iterates over the given set of field names and applies each anonymizer
    to the corresponding field in the dictionary, if present. The anonymizers are expected
    to implement an `anonymize` method that takes the field value, field name, and object type
    as arguments. Only fields present in the dictionary and listed in `fields_to_anonymize`
    are anonymized.

    Args:
        obj: The encoded dictionary whose fields are to be anonymized.
        fields_to_anonymize: A set of field names within the dictionary to anonymize.
        anonymizers: A list of anonymizer instances to apply to each field.
        object_type: A string indicating the type of object ('span' or 'trace'),
            providing context for anonymization.

    Returns:
        The dictionary with specified fields anonymized using the provided anonymizers.
    """
    if isinstance(obj, dict):
        for field_name in fields_to_anonymize:
            if field_name == "error_info":
                _anonymize_error_info(obj.get(field_name), anonymizers, object_type)
            elif field_name in obj:
                for anonymizer_instance in anonymizers:
                    anonymize_kwargs: Dict[str, Any] = {
                        "field_name": field_name,
                        "object_type": object_type,
                    }
                    obj[field_name] = anonymizer_instance.anonymize(
                        obj[field_name], **anonymize_kwargs
                    )

    return obj


_ERROR_INFO_TEXT_FIELDS = ("message", "traceback")


def _anonymize_error_info(
    error_info: Any,
    anonymizers: List[anonymizer.Anonymizer],
    object_type: Literal["span", "trace"],
) -> None:
    # Only the free-text parts are anonymized, one string at a time: error_info
    # must keep its shape and exception_type, or the whole span or trace fails
    # validation and is dropped, e.g. when an anonymizer returns one fixed value.
    if not isinstance(error_info, dict):
        return

    for key in _ERROR_INFO_TEXT_FIELDS:
        value = error_info.get(key)
        if not isinstance(value, str):
            continue
        for anonymizer_instance in anonymizers:
            value = anonymizer_instance.anonymize(
                value, field_name=f"error_info.{key}", object_type=object_type
            )
        error_info[key] = value if isinstance(value, str) else str(value)


def anonymize_message_in_place(message: messages.AnonymizableMessage) -> None:
    """Run the registered anonymizers over the message's fields once, so that
    what is extracted as attachments or stored for replay is already anonymized."""
    if message.anonymized or not opik.hooks.has_anonymizers():
        return

    object_type: Literal["span", "trace"] = (
        "span"
        if isinstance(message, (messages.CreateSpanMessage, messages.UpdateSpanMessage))
        else "trace"
    )
    fields = {
        name: getattr(message, name)
        for name in message.fields_to_anonymize()
        if getattr(message, name) is not None
    }
    anonymized_fields = encode_and_anonymize(
        fields, fields_to_anonymize=set(fields), object_type=object_type
    )
    for name, value in anonymized_fields.items():
        setattr(message, name, value)
    message.anonymized = True
