# PayLedger — Arquitetura e Plano de Implementação

## 1. Visão Geral

O **PayLedger** é uma API REST financeira (carteira digital e motor de transferências) construída em **Java + Spring Boot** com foco em **consistência forte de dados, controle de concorrência, idempotência e auditabilidade**.

### Escopo
* **Inclui:** gestão de contas, depósitos, saques, transferências entre contas, estornos, livro-razão (ledger) imutável, proteção contra duplicidade (`Idempotency-Key`), prevenção de saldo negativo sob alta concorrência e documentação OpenAPI.
* **Não inclui:** frontend, integração com gateways externos reais ou mensageria distribuída (o foco aqui é domínio transacional ACID em banco relacional).

---

## 2. Stack Técnica

* **Linguagem & Framework:** Java 21, Spring Boot 3.4+ (Web, Data JPA, Validation)
* **Banco de Dados & Migrações:** PostgreSQL 16 + Flyway
* **Documentação:** Springdoc OpenAPI 3 (Swagger UI)
* **Testes:** JUnit 5, Mockito, Testcontainers (PostgreSQL real em testes de integração e concorrência)
* **Infraestrutura & CI:** Docker, Docker Compose, GitHub Actions (Maven/Gradle)

---

## 3. Modelagem de Dados (PostgreSQL)

Valores monetários usam `NUMERIC(19, 2)` no banco e `BigDecimal` no Java (nunca `double`/`float`).

* **`accounts`**
  * `id` (UUID, PK), `owner_name`, `document` (CPF/CNPJ único), `balance` (`NUMERIC(19,2)`, `CHECK (balance >= 0)`), `status` (`ACTIVE`, `BLOCKED`), `version` (BIGINT), `created_at`, `updated_at`.
* **`transactions`**
  * `id` (UUID, PK), `type` (`DEPOSIT`, `WITHDRAWAL`, `TRANSFER`, `REVERSAL`), `status` (`COMPLETED`, `FAILED`), `amount` (`NUMERIC(19,2)`, `CHECK (amount > 0)`), `source_account_id` (FK nullable), `target_account_id` (FK nullable), `reference_transaction_id` (FK nullable para estornos), `description`, `created_at`.
* **`ledger_entries`** *(trilha contábil imutável — nunca sofre `UPDATE` ou `DELETE`)*
  * `id` (UUID, PK), `transaction_id` (FK), `account_id` (FK), `entry_type` (`DEBIT`, `CREDIT`), `amount` (`NUMERIC(19,2)`), `balance_after` (`NUMERIC(19,2)`), `created_at`.
* **`idempotency_keys`**
  * `key` (VARCHAR, PK), `request_hash` (SHA-256 do payload), `http_status` (INT), `response_body` (JSONB), `created_at`, `expires_at`.

---

## 4. Regras Críticas de Engenharia

1. **Controle de Concorrência e Prevenção de Deadlock:**
   * Operações que alteram saldo usam `PESSIMISTIC_WRITE` (`SELECT ... FOR UPDATE`) nas contas envolvidas dentro de `@Transactional`.
   * Em transferências (`A -> B`), os locks são sempre adquiridos em **ordem determinística por UUID** (`min(id)` antes de `max(id)`), eliminando deadlocks quando `A -> B` e `B -> A` ocorrem simultaneamente.
2. **Idempotência Obrigatória:**
   * `POST` de depósito, saque, transferência e estorno exigem o header `Idempotency-Key`.
   * Mesma chave + mesmo payload retorna a resposta salva sem reprocessar.
   * Mesma chave + payload diferente retorna `422 Unprocessable Entity` (ou `409 Conflict`).
3. **Imutabilidade Financeira:**
   * Nenhuma transação é editada ou apagada. Estornos criam uma nova transação `REVERSAL` com lançamentos inversos no `ledger_entries`.
4. **Padronização de Erros (RFC 7807):**
   * Exceções de domínio (`InsufficientBalanceException`, `AccountBlockedException`, `IdempotencyConflictException`) tratadas via `@RestControllerAdvice` retornando `ProblemDetail`.

---

## 5. Endpoints Principais (`/api/v1`)

| Método | Rota | Descrição |
| :--- | :--- | :--- |
| `POST` | `/accounts` | Cria nova conta com saldo inicial `0.00` |
| `GET` | `/accounts/{id}` | Consulta dados e saldo atual da conta |
| `GET` | `/accounts/{id}/statement` | Extrato paginado (`ledger_entries`) com filtro por período |
| `POST` | `/transactions/deposit` | Realiza depósito (requer `Idempotency-Key`) |
| `POST` | `/transactions/withdraw` | Realiza saque validando saldo (requer `Idempotency-Key`) |
| `POST` | `/transactions/transfer` | Transfere entre contas com lock ordenado (requer `Idempotency-Key`) |
| `POST` | `/transactions/{id}/reverse` | Estorna uma transação concluída (requer `Idempotency-Key`) |

---

## 6. Plano de Execução em Fases

* **Fase 1 — Fundação & Migrações:** setup Spring Boot 3 + Java 21, `docker-compose.yml` (PostgreSQL 16), migrações Flyway (`V1__init_schema.sql`), entidades JPA e CRUD básico de `accounts` + Swagger UI.
* **Fase 2 — Motor Transacional & Ledger:** depósitos, saques, transferências com `PESSIMISTIC_WRITE` ordenado, gravação no `ledger_entries`, estornos e tratamento global de erros (`ProblemDetail`).
* **Fase 3 — Idempotência & Extrato:** implementação do filtro/serviço de `Idempotency-Key` com hash de payload e endpoint de extrato paginado com índices compostos (`account_id, created_at DESC`).
* **Fase 4 — Testes de Concorrência, CI & Documentação:** testes unitários (JUnit 5 + Mockito), testes de integração com Testcontainers (incluindo teste multi-thread disparando 20 saques simultâneos na mesma conta para provar que o saldo nunca fica negativo e teste de transferência cruzada sem deadlock), pipeline GitHub Actions e `README.md` final.
