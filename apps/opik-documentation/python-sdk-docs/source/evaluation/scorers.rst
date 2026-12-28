Experiment scorers
==================

Built-in functions that score a whole experiment, for the
``experiment_scoring_functions`` argument of :func:`opik.evaluation.evaluate`.
See `Computing experiment-level metrics <https://www.comet.com/docs/opik/evaluation/advanced/evaluate_your_llm>`_
for examples and how to read the scores.

consistency
-----------

.. autofunction:: opik.evaluation.scorers.consistency.flakiness

comparison
----------

.. autofunction:: opik.evaluation.scorers.comparison.versus_baseline
