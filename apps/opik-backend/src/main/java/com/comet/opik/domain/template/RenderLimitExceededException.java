package com.comet.opik.domain.template;

import lombok.experimental.StandardException;

/**
 * Thrown when rendering templates would produce more than {@link RenderLimit} allows, so callers see it as an invalid
 * argument and the parser can tell it apart from a malformed template.
 */
@StandardException
public class RenderLimitExceededException extends IllegalArgumentException {
}
