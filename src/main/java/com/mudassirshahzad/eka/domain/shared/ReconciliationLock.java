package com.mudassirshahzad.eka.domain.shared;

/**
 * Advisory lock preventing multiple application instances from executing reconciliation
 * concurrently.
 */
public interface ReconciliationLock {

    boolean tryLock();

    void unlock();
}
