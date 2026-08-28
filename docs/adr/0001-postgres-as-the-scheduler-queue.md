# ADR 0001: PostgreSQL is the queue, not a broker

**Status:** accepted · **Date:** 2026-08-28

## Context

A distributed scheduler needs somewhere to hold work that several instances can
claim from without duplicating it. The obvious options are a message broker
(Redis Streams, RabbitMQ, SQS, Kafka) or the database we already have.

## Decision

Use PostgreSQL. Scheduled runs are materialised as `job_executions` rows and
claimed with `SELECT ... FOR UPDATE SKIP LOCKED`.

## Reasoning

The execution history has to be durable and queryable regardless — the brief
requires start time, end time, duration, status and failure reason for every
execution, and the console reads all of it. That means Postgres is already the
source of truth. Adding a broker would introduce a second store that has to be
kept consistent with the first, and the classic failure mode is a message
delivered but never recorded, or recorded but never delivered.

Keeping both in one database makes claiming and recording a single transaction,
which removes that whole class of bug. `SKIP LOCKED` gives lock-free fan-out
across replicas with no coordinator.

## Consequences

- Every worker polls the same hot index. This binds at a few hundred executions
  per second — documented in ARCHITECTURE.md §14.1 as the first thing to break.
- Mitigations available in place, in order: jittered poll intervals, larger claim
  batches, then sharding the claim by `hashtext(job_id) % N`.
- Past that, a broker becomes correct, with Postgres retained as the ledger.

## Alternatives rejected

- **Redis-backed queue.** Fast, but adds a second durability story for data that
  must survive a restart, and the brief explicitly requires persistence.
- **Kafka.** Wrong shape. This is a work queue with per-item acknowledgement, not
  an ordered log with consumer offsets.
