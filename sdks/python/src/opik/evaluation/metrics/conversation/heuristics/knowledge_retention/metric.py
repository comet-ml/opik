"""Heuristic metric for knowledge retention across conversation turns."""

from __future__ import annotations

import functools
import re
from typing import Callable, List, Optional, Sequence, Set, Tuple

from opik.evaluation.metrics.conversation import types as conversation_types
from opik.evaluation.metrics.conversation.conversation_thread_metric import (
    ConversationThreadMetric,
)
from opik.evaluation.metrics.score_result import ScoreResult
from opik.evaluation.preprocessing import normalize_text

_MIN_TOKEN_LENGTH = 4
_STOPWORDS = {
    "the",
    "this",
    "that",
    "with",
    "have",
    "from",
    "about",
    "there",
    "which",
    "would",
    "could",
    "should",
    "name",
    "number",
}

_REQUEST_KEYWORDS = {
    "need",
    "please",
    "help",
    "can",
    "could",
    "would",
    "should",
    "shall",
    "may",
    "might",
    "want",
    "tell",
    "explain",
    "show",
    "give",
    "provide",
    "let",
    "allow",
    "request",
}

# A user turn often states facts and asks for something in the same message
# ("I'm vegan. Can you plan my dinners?"), so the request rule below is applied
# to each sentence rather than to the whole turn. A sentence ends at ".", "!"
# or "?" before whitespace, or at a line break.
_SENTENCE_BOUNDARY = re.compile(r"(?<=[.!?])\s+|\n+")

# Inside a sentence, a request can also follow a fact after a comma or a
# semicolon ("I'm vegan, can you plan my dinners?").
_CLAUSE_BOUNDARY = re.compile(r"[,;]\s+")

# "May" is a month as well as a request word, so it only marks a request right
# before "I" or "we" ("May I ...", "So may we ..."), and not after a number, an
# ordinal or a date word ("3rd May I fly ...", "In May I moved ...").
_AMBIGUOUS_REQUEST_KEYWORDS = {"may"}
_DAY_NUMBER = re.compile(r"\d+(?:st|nd|rd|th)?")
_FIRST_PERSON = {"i", "we"}
_DATE_LEAD_WORDS = {
    "after",
    "around",
    "before",
    "in",
    "since",
    "last",
    "next",
    "this",
    "by",
    "until",
    "till",
    "from",
    "during",
    "early",
    "late",
    "mid",
    "of",
    "on",
}

# A clause before a request is kept only when it says something about the user
# ("I'm vegan, ...", "My budget is 50 dollars, ..."), so an open-ended lead-in
# ("If possible, ...", "When you get a chance, ...") is not kept as a fact.
_USER_WORDS = _FIRST_PERSON | {
    "im",
    "ive",
    "id",
    "me",
    "my",
    "mine",
    "myself",
    "weve",
    "us",
    "our",
    "ours",
    "ourselves",
}

# Words that open a question, used only for clauses of a sentence with a "?",
# so that a relative clause ("..., which is cold.") is not a question.
_QUESTION_OPENERS = {
    "what",
    "when",
    "where",
    "which",
    "who",
    "whom",
    "whose",
    "why",
    "how",
    "do",
    "does",
    "did",
    "is",
    "are",
    "was",
    "were",
    "will",
}

# In a turn that makes a request, a sentence made only of these words is not a
# fact to retain: greetings and thanks ("Hello there.", "Thank you so much.") and
# lead-ins written as their own sentence ("Also.", "Quick question.").
_FILLER_WORDS = {
    "hello",
    "thanks",
    "thank",
    "okay",
    "good",
    "morning",
    "afternoon",
    "evening",
    "greetings",
    "cheers",
    "much",
    "very",
    "again",
    "everyone",
    "also",
    "actually",
    "anyway",
    "honestly",
    "sorry",
    "great",
    "sure",
    "quick",
    "question",
    "more",
    "thing",
}


class KnowledgeRetentionMetric(ConversationThreadMetric):
    """
    Measure how many user-provided facts resurface in the closing assistant reply.

    The metric extracts salient, non-stopword terms from the user turns before that
    reply, excluding explicit requests (for example, questions or pleas for help). When the
    final assistant response omits those key terms, the score drops, signalling the
    assistant may have forgotten essential context. Scores range from `0.0`
    (nothing retained) to `1.0` (all extracted facts referenced).

    Args:
        name: Display name for the metric result. Defaults to
            ``"knowledge_retention_metric"``.
        track: Whether the metric should automatically track results. Defaults to
            ``True``.
        project_name: Optional Opik project name for tracking. Defaults to ``None``.
        turns_to_consider: How many of the earliest user turns should be mined for
            facts. Defaults to ``5``.

    Example:
        >>> from opik.evaluation.metrics import KnowledgeRetentionMetric
        >>> conversation = [
        ...     {"role": "user", "content": "My new router is a Netgear Nighthawk."},
        ...     {"role": "assistant", "content": "Great choice!"},
        ...     {"role": "user", "content": "Please remind me about the Netgear router setup."},
        ...     {
        ...         "role": "assistant",
        ...         "content": "Be sure to update the Netgear Nighthawk router firmware first.",
        ...     },
        ... ]
        >>> metric = KnowledgeRetentionMetric(turns_to_consider=3)
        >>> result = metric.score(conversation)
        >>> float(result.value)  # doctest: +SKIP
        1.0
    """

    def __init__(
        self,
        name: str = "knowledge_retention_metric",
        track: bool = True,
        project_name: Optional[str] = None,
        turns_to_consider: int = 5,
    ) -> None:
        super().__init__(name=name, track=track, project_name=project_name)
        self._turns_to_consider = turns_to_consider
        self._normalizer: Callable[[str], str] = functools.partial(
            normalize_text,
            keep_emoji=False,
            remove_punctuation=True,
        )

    def score(
        self,
        conversation: conversation_types.Conversation,
        **ignored_kwargs: object,
    ) -> ScoreResult:
        user_turns: List[str] = []
        assistant_turns: List[str] = []
        # User turns stated before the latest assistant reply: the reply cannot
        # retain what the user only said after it.
        turns_before_reply = 0
        for message in conversation:
            content = message.get("content")
            role = message.get("role")
            if not content or not role:
                continue
            if role == "user":
                statements = self._extract_statements(content)
                # A turn with no fact words left ("Ok. Can you add bread?")
                # must not take one of the ``turns_to_consider`` slots.
                if not self._extract_terms([statements]):
                    continue
                user_turns.append(statements)
            elif role == "assistant":
                assistant_turns.append(content)
                turns_before_reply = len(user_turns)

        if not assistant_turns:
            return ScoreResult(
                value=0.0, name=self.name, reason="No assistant turns", metadata={}
            )

        reference_facts = self._extract_terms(
            user_turns[:turns_before_reply][: self._turns_to_consider]
        )
        if not reference_facts:
            return ScoreResult(
                value=1.0, name=self.name, reason="No facts to retain", metadata={}
            )

        final_response = assistant_turns[-1]
        final_terms = self._extract_terms([final_response])

        retained = reference_facts & final_terms
        score = len(retained) / len(reference_facts)

        metadata = {
            "reference_terms": sorted(reference_facts),
            "retained_terms": sorted(retained),
        }

        return ScoreResult(
            value=score,
            name=self.name,
            reason=f"Retained {len(retained)} of {len(reference_facts)} reference terms",
            metadata=metadata,
        )

    def _extract_terms(self, texts: Sequence[str]) -> Set[str]:
        tokens: Set[str] = set()
        for text in texts:
            normalized = self._normalizer(text)
            for token in normalized.split():
                token = token.strip()
                if len(token) < _MIN_TOKEN_LENGTH or token in _STOPWORDS:
                    continue
                tokens.add(token)
        return tokens

    def _extract_statements(self, text: str) -> str:
        """Return the facts stated in a user turn: each sentence loses the part
        from where a request starts, so a question in one sentence or clause no
        longer discards the facts stated next to it. In a turn that made a
        request, a greeting-only sentence ("Hello there.") is dropped too."""
        statements = []
        made_request = False
        for sentence in _SENTENCE_BOUNDARY.split(text):
            statement, sentence_made_request = self._drop_request_clauses(sentence)
            made_request = made_request or sentence_made_request
            if statement:
                statements.append(statement)
        if made_request:
            statements = [
                statement for statement in statements if not self._is_filler(statement)
            ]
        return " ".join(statements)

    def _drop_request_clauses(self, sentence: str) -> Tuple[str, bool]:
        """Return the clauses about the user before the one that opens a
        request, the whole sentence if it has no request, or nothing if it is a
        request throughout ("Italian food, please."), and whether the sentence
        made a request."""
        if not sentence.strip():
            return "", False
        is_question = "?" in sentence
        clauses = _CLAUSE_BOUNDARY.split(sentence)
        for index, clause in enumerate(clauses):
            if self._opens_request(clause, is_question):
                statement = ", ".join(
                    kept for kept in clauses[:index] if self._mentions_user(kept)
                )
                if self._is_user_request(statement):
                    return "", True
                return statement, True
        if self._is_user_request(sentence):
            return "", True
        return sentence, False

    def _opens_request(self, clause: str, is_question: bool) -> bool:
        tokens = self._normalizer(clause).split()
        if len(tokens) < 2:
            return False
        if _is_request_word(tokens, 0) or (
            is_question and tokens[0] in _QUESTION_OPENERS
        ):
            return True
        return tokens[0] in _FIRST_PERSON and _is_request_word(tokens, 1)

    def _mentions_user(self, clause: str) -> bool:
        return any(token in _USER_WORDS for token in self._normalizer(clause).split())

    def _is_filler(self, statement: str) -> bool:
        terms = self._extract_terms([statement])
        return bool(terms) and terms <= _FILLER_WORDS

    def _is_user_request(self, text: str) -> bool:
        if "?" in text:
            return True

        tokens = self._normalizer(text).split()
        return any(_is_request_word(tokens, index) for index in range(len(tokens)))


def _is_request_word(tokens: List[str], index: int) -> bool:
    token = tokens[index]
    if token not in _REQUEST_KEYWORDS:
        return False
    if token not in _AMBIGUOUS_REQUEST_KEYWORDS:
        return True
    if index + 1 >= len(tokens) or tokens[index + 1] not in _FIRST_PERSON:
        return False
    previous = tokens[index - 1] if index > 0 else ""
    return previous not in _DATE_LEAD_WORDS and not _DAY_NUMBER.fullmatch(previous)
