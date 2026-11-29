package org.example.confirmation;

/**
 * Contract for obtaining the user's confirmation before a sensitive operation.
 *
 * <p>Contract for callers: the calling operation may proceed with changes
 * <b>only</b> when {@link ConfirmationResult#isConfirmed()} is true. Every
 * other outcome ({@code DECLINED_BY_USER}, {@code CANCELLED_BY_USER},
 * {@code CONFIRMATION_INCOMPLETE}, {@code CONFIRMATION_UNAVAILABLE},
 * {@code CONFIRMATION_FAILED}, {@code CONFIRMATION_TIMEOUT}) means the
 * operation must stop without any writes to Confluence.
 *
 * <p>Contract for implementations: {@link #confirm(ConfirmationRequest)} must
 * never throw. All failures (missing capability, transport errors, timeouts)
 * are reported as the corresponding outcome, not as exceptions.
 */
public interface UserConfirmationProvider {

    /**
     * Asks the user to confirm the given operation.
     *
     * @param request description of the operation, page and version to confirm
     * @return the confirmation result; never null
     */
    ConfirmationResult confirm(ConfirmationRequest request);
}
