from typing import AbstractSet, Dict, Any, Set, List, Literal

import opik.hooks
from opik.hooks import anonymizer_hook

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
    # one snapshot, so the registry cannot change between the check and the use
    anonymizers = list(opik.hooks.get_anonymizers())
    if not anonymizers:
        return encoded_obj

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


def anonymize_fields(
    fields: Dict[str, Any],
    object_type: Literal["span", "trace"],
    anonymizers: List[anonymizer.Anonymizer],
    encode: bool = True,
) -> Dict[str, Any]:
    """The fields that are not None, encoded and run through the given anonymizers."""
    present = {name: value for name, value in fields.items() if value is not None}
    if encode:
        present = jsonable_encoder.encode(present)
    return anonymize_encoded_obj(
        obj=present,
        fields_to_anonymize=set(present),
        anonymizers=anonymizers,
        object_type=object_type,
    )


def anonymize_message_in_place(message: messages.AnonymizableMessage) -> None:
    """Apply the anonymizers registered since the message was last anonymized, so
    that what is extracted as attachments or stored for replay is anonymized, and
    an anonymizer registered later still runs before the message is sent."""
    pending = [
        (number, anonymizer_)
        for number, anonymizer_ in anonymizer_hook.get_numbered_anonymizers()
        if number > message.anonymized_through
    ]
    if not pending:
        return

    object_type: Literal["span", "trace"] = (
        "span"
        if isinstance(message, (messages.CreateSpanMessage, messages.UpdateSpanMessage))
        else "trace"
    )
    fields = {
        name: getattr(message, name)
        for name in ("input", "output", "metadata", "error_info")
    }
    anonymized_fields = anonymize_fields(
        fields,
        object_type=object_type,
        anonymizers=[anonymizer_ for _, anonymizer_ in pending],
        encode=not message.anonymized_through,
    )
    for name, value in anonymized_fields.items():
        setattr(message, name, value)
    message.anonymized_through = max(number for number, _ in pending)
