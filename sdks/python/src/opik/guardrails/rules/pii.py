from typing import List, Dict, Any

from . import rule
from .. import schemas


class PII(rule.Rule):
    """
    Rule that detects personally identifiable information (PII) in the text.

    Checked by the Opik backend.
    """

    def __init__(self, entities: List[str]) -> None:
        """
        Initialize a PII rule.

        Args:
            entities: Classes of personal data to detect, any of "PERSON", "EMAIL_ADDRESS",
                "PHONE_NUMBER", "LOCATION" (postal address), "CREDIT_CARD", "BANK_ACCOUNT"
                (bank account or routing number), "IBAN_CODE", "GOVERNMENT_ID" (social security,
                national ID, passport or driver's license number), "IP_ADDRESS", "URL", "CRYPTO"
                (wallet address), "NRP" (vehicle registration plate) and "MEDICAL_LICENSE".
        """
        self._entities = entities

    def get_validation_configs(self) -> List[Dict[str, Any]]:
        return [
            {
                "type": schemas.ValidationType.PII,
                "config": {"entities": self._entities},
            }
        ]
