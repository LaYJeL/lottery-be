package com.game.lottery.persistence;

import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

import java.sql.SQLException;
import java.util.Optional;

/**
 * Reads PostgreSQL error details from (wrapped) exceptions, so integrity errors are mapped by constraint name and
 * SQLState instead of by exception type (spec 4.5, 7.6 step 12, 8.2 step 5).
 */
public final class PgErrors {

    /** {@code unique_violation}. */
    public static final String UNIQUE_VIOLATION = "23505";
    /** {@code check_violation}. */
    public static final String CHECK_VIOLATION = "23514";
    /** {@code lock_not_available} (lock timeout). */
    public static final String LOCK_NOT_AVAILABLE = "55P03";

    private PgErrors() {
    }

    /** Name of the violated constraint, if the root cause is a {@link PSQLException} that reports one. */
    public static Optional<String> constraintName(Throwable error) {
        return findPsqlException(error)
                .map(PSQLException::getServerErrorMessage)
                .map(ServerErrorMessage::getConstraint);
    }

    /** SQLState of the first {@link PSQLException} (or other {@link SQLException}) in the cause chain. */
    public static Optional<String> sqlState(Throwable error) {
        Optional<PSQLException> psql = findPsqlException(error);
        if (psql.isPresent()) {
            return Optional.ofNullable(psql.get().getSQLState());
        }
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException sql && sql.getSQLState() != null) {
                return Optional.of(sql.getSQLState());
            }
            current = next(current);
        }
        return Optional.empty();
    }

    /** {@code true} when the error is a unique violation of exactly {@code constraint}. */
    public static boolean isUniqueViolation(Throwable error, String constraint) {
        return sqlState(error).filter(UNIQUE_VIOLATION::equals).isPresent()
                && constraintName(error).filter(constraint::equals).isPresent();
    }

    private static Optional<PSQLException> findPsqlException(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof PSQLException psql) {
                return Optional.of(psql);
            }
            current = next(current);
        }
        return Optional.empty();
    }

    private static Throwable next(Throwable current) {
        if (current instanceof SQLException sql && sql.getNextException() != null
                && sql.getNextException() != current) {
            return sql.getNextException();
        }
        Throwable cause = current.getCause();
        return cause == current ? null : cause;
    }
}
