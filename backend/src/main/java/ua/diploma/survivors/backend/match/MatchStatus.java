package ua.diploma.survivors.backend.match;

public enum MatchStatus {
    /** Лобі стартувало, квитки видано, але на сервер ще ніхто не зайшов. */
    ALLOCATED,
    RUNNING,
    FINISHED,
    /** Усі вийшли, сервер зупинили або звіт так і не надійшов. */
    ABORTED,
    /** Звіт надійшов, але не пройшов перевірку на правдоподібність. */
    REJECTED
}
