package com.examplatform.assessment.api;

/** A paper is editable until frozen; freezing happens when an exam using it is published (PRD EXM-4). */
public enum PaperStatus {
    DRAFT,
    FROZEN
}
