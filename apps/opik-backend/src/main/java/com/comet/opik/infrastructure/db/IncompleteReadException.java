package com.comet.opik.infrastructure.db;

import lombok.experimental.StandardException;

/** A replica returned fewer rows than the preceding write reported. */
@StandardException
public class IncompleteReadException extends IllegalStateException {
}
