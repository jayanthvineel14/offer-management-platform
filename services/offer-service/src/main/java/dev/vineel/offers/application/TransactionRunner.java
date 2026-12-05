package dev.vineel.offers.application;

import java.util.function.Supplier;

/**
 * Runs work in a database transaction. A runtime exception thrown by the work
 * rolls the transaction back and is rethrown.
 */
public interface TransactionRunner {

    <T> T inTransaction(Supplier<T> work);
}
