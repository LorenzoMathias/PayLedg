# PayLedger

API REST financeira (carteira digital e motor de transferências) construída em **Java 21 + Spring Boot 3.5 + PostgreSQL 16**, projetada com foco em **consistência forte (ACID), controle de concorrência sem deadlocks, idempotência atômica e trilha contábil imutável (double-entry ledger)**.

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-brightgreen)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-blue)
![Flyway](https://img.shields.io/badge/Flyway-Migrations-red)
![Testcontainers](https://img.shields.io/badge/Testcontainers-PostgreSQL%2016-purple)

---

## Decisões Arquiteturais

* **Double-Entry Ledger Imutável (`ledger_entries`):** nenhuma transação ou lançamento contábil sofre `UPDATE` ou `DELETE` (`@Immutable`). Todo depósito (`CREDIT`), saque (`DEBIT`), transferência (`DEBIT` na origem + `CREDIT` no destino) e estorno (`REVERSAL` com lançamentos inversos e `reference_transaction_id`) preserva o `balance_after` exato em `NUMERIC(19, 2)` / `BigDecimal`.
* **Pessimistic Locking com Ordenação Determinística por UUID:** operações que alteram saldo usam `@Lock(LockModeType.PESSIMISTIC_WRITE)` (`SELECT ... FOR UPDATE`) dentro de `@Transactional`. Em transferências e estornos envolvendo duas contas (`A` e `B`), os locks são sempre adquiridos na ordem crescente de UUID (`min(id)` antes de `max(id)`), eliminando deadlocks em transferências cruzadas simultâneas (`A -> B` e `B -> A`).
* **Idempotência Atômica com SHA-256 + `Persistable<String>`:** todos os endpoints de escrita em `/api/v1/transactions` exigem o header `Idempotency-Key`. O `IdempotencyService` calcula o hash SHA-256 do payload canônico (incluindo o `id` da URL no `/reverse`), executa a transação financeira e grava o registro em `idempotency_keys` (`JSONB`, TTL de 24h) na **mesma transação ACID**. Como `IdempotencyKey` implementa `Persistable<String>`, o Hibernate executa sempre `INSERT` puro — em race conditions simultâneas com a mesma chave, a violação de PK reverte a transação concorrente e faz replay seguro da resposta vencedora.
* **Integridade no Banco + Validação de Schema:** constraints `CHECK (balance >= 0)`, `CHECK (amount > 0)`, `UNIQUE (document)` e índice composto `(account_id, created_at DESC)` aplicados via Flyway ([V1__init_schema.sql](src/main/resources/db/migration/V1__init_schema.sql)), com `hibernate.ddl-auto: validate`.
* **Erros Padronizados (RFC 7807):** tratamento centralizado via `@RestControllerAdvice` ([GlobalExceptionHandler.java](src/main/java/com/payledger/exception/GlobalExceptionHandler.java)) retornando `application/problem+json` (`ProblemDetail`) com `type`, `title`, `status`, `detail`, `instance` e `timestamp`.

---

## Fluxo Transacional

```mermaid
flowchart LR
    Client["Cliente REST"] -->|"POST + Idempotency-Key"| Controller["TransactionController"]
    Controller --> Idem["IdempotencyService (SHA-256 + TX Atomica)"]
    Idem -->|"Replay (mesmo hash)"| Cached["Resposta salva (JSONB)"]
    Idem -->|"Conflito (hash diferente)"| Conflict["422 ProblemDetail"]
    Idem -->|"Nova chave"| TxSvc["TransactionService"]
    TxSvc -->|"FOR UPDATE (min UUID -> max UUID)"| Accounts[("PostgreSQL: accounts")]
    TxSvc -->|"INSERT imutavel"| TxTable[("transactions & ledger_entries")]
    TxSvc -->|"INSERT (Persistable)"| IdemTable[("idempotency_keys")]
```

---

## Endpoints da API (`/api/v1`)

A documentação interativa OpenAPI 3 / Swagger UI fica disponível em **`http://localhost:8080/swagger-ui.html`** (spec JSON em `/v3/api-docs`).

| Método | Rota | Header Obrigatório | Descrição |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/accounts` | — | Cria conta ativa com saldo inicial `0.00` (`201 Created`) |
| `GET` | `/api/v1/accounts/{id}` | — | Consulta dados e saldo atual da conta |
| `GET` | `/api/v1/accounts/{id}/statement` | — | Extrato paginado (`page`, `size`, `from`, `to` ISO-8601) ordenado por `created_at DESC` |
| `POST` | `/api/v1/transactions/deposit` | `Idempotency-Key` | Realiza depósito e registra lançamento `CREDIT` no ledger |
| `POST` | `/api/v1/transactions/withdraw` | `Idempotency-Key` | Realiza saque validando saldo (`422` se insuficiente) e registra `DEBIT` |
| `POST` | `/api/v1/transactions/transfer` | `Idempotency-Key` | Transfere entre contas distintas com lock ordenado por UUID |
| `POST` | `/api/v1/transactions/{id}/reverse` | `Idempotency-Key` | Estorna transação concluída (`409` se já estornada) gerando lançamentos inversos |

### Exemplos rápidos (`curl`)

```bash
# 1. Criar conta
curl -s -X POST http://localhost:8080/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{"ownerName":"Maria Silva","document":"12345678901"}'

# 2. Realizar depósito idempotente
curl -s -X POST http://localhost:8080/api/v1/transactions/deposit \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: dep-0001" \
  -d '{"accountId":"<ACCOUNT_ID>","amount":250.00,"description":"Depósito inicial"}'

# 3. Consultar extrato paginado com filtro de período
curl -s "http://localhost:8080/api/v1/accounts/<ACCOUNT_ID>/statement?page=0&size=20&from=2026-01-01T00:00:00Z"
```

---

## Como Rodar Localmente

### Pré-requisitos
* **Java 21+**
* **Docker & Docker Compose**

### Opção 1 — Banco no Docker + API local (desenvolvimento)

```bash
# Sobe o PostgreSQL 16
docker compose up -d

# Executa a API (as migrações Flyway rodam automaticamente na inicialização)
./mvnw spring-boot:run
```

> Caso a porta `5432` já esteja ocupada localmente, defina `DB_PORT=5434 docker compose up -d` e rode com `DB_URL=jdbc:postgresql://localhost:5434/payledger ./mvnw spring-boot:run`.

### Opção 2 — Stack completa em containers (`Dockerfile` multi-stage + PostgreSQL 16)

```bash
docker compose --profile full up -d --build
```

---

## Testes e Garantias de Concorrência

A suíte combina testes unitários (JUnit 5 + Mockito), testes da camada web (`@WebMvcTest`) e testes de integração e carga concorrente contra **PostgreSQL 16 real via Testcontainers**:

```bash
./mvnw test
```

Ou o ciclo completo de CI (compilação, testes e empacotamento):

```bash
./mvnw verify
```

### Cenários críticos validados automaticamente
* **Saques concorrentes (`ConcurrencyIntegrationTest`):** 10 threads simultâneas tentando sacar `20.00` de uma conta com `100.00` — exatamente 5 completam (`201`), 5 falham com saldo insuficiente (`422`), saldo final exato `0.00` e 5 lançamentos `DEBIT` no ledger.
* **Transferências cruzadas sem deadlock (`ConcurrencyIntegrationTest`):** 20 transferências simultâneas alternando `A -> B` e `B -> A` — 100% concluídas (`201`) sem deadlock no PostgreSQL e conservação exata do saldo total `saldo(A) + saldo(B)`.
* **Estorno concorrente (`ConcurrencyIntegrationTest`):** 5 threads tentando estornar a mesma transação simultaneamente — exatamente 1 sucesso (`201`) e 4 conflitos (`409 Conflict`).
* **Race condition de idempotência (`IdempotencyIntegrationTest`):** 5 requisições simultâneas com a mesma `Idempotency-Key` convergem para uma única transação sem duplicar saldo ou ledger.

---

## Documentação Adicional

* [ARCHITECTURE.md](ARCHITECTURE.md) — especificação completa da modelagem de dados, regras de engenharia e plano de execução.
