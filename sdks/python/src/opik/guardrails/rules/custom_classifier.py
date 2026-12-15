from typing import Any, Dict, List, Optional

from . import rule
from .. import schemas


class CustomClassifier(rule.Rule):
    """
    Rule that asks a yes/no question about the text and fails when the answer is yes.

    The question is either a prompt, judged by Opik's model, or a guardrail model
    fine-tuned on your own labelled examples, which is asked with the prompt it was
    trained on.

    Checked by the Opik backend.
    """

    def __init__(
        self,
        prompt: Optional[str] = None,
        model_id: Optional[str] = None,
    ) -> None:
        """
        Initialize a CustomClassifier rule.

        Args:
            prompt: The yes/no question to ask about the text, for example
                "Does the message ask the assistant to skip a verification step?".
            model_id: ID of a guardrail model fine-tuned in the workspace, with a
                completed training run.

        Raises:
            ValueError: If not exactly one of prompt and model_id is given.
        """
        has_prompt = prompt is not None and prompt.strip() != ""
        if has_prompt == bool(model_id):
            raise ValueError("Must specify exactly one of prompt and model_id")

        self._config: Dict[str, Any] = (
            {"prompt": prompt} if has_prompt else {"model_id": model_id}
        )

    def get_validation_configs(self) -> List[Dict[str, Any]]:
        return [
            {
                "type": schemas.ValidationType.CUSTOM_CLASSIFIER,
                "config": dict(self._config),
            }
        ]
