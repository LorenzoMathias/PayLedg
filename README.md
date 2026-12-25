# PayLedger

API REST de carteira digital e transferências feita com Java 21, Spring Boot 3.5 e PostgreSQL 16.

O projeto foi criado para praticar problemas comuns em sistemas financeiros, como controle de concorrência em saldo, prevenção de deadlocks, idempotência em requisições repetidas e registro imutável de lançamentos no modelo double-entry ledger.

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-brightgreen)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-blue)
![Flyway](https://img.shields.io/badge/Flyway-Migrations-red)
![Testcontainers](https://img.shields.io/badge/Testcontainers-PostgreSQL%2016-purple)

## Principais decisões

- **Ledger imutável:** nenhuma transação ou lançamento é alterado ou removido. Depósitos, saques, transferências e estornos sempre geram novos registros na tabela `ledger_entries`, mantendo o histórico de saldo em `BigDecimal`.
- **Concorrência sem deadlock:** operações que alteram saldo usam lock pessimista com `SELECT ... FOR UPDATE` dentro da transação. Em transferências e estornos entre duas contas, o lock é sempre adquirido na ordem crescente de UUID para evitar deadlocks quando duas contas transferem uma para a outra ao mesmo tempo.
- **Idempotência nas rotas de escrita:** todos os endpoints em `/api/v1/transactions` exigem o header `Idempotency-Key`. O serviço gera um hash SHA-256 do payload e salva a chave junto com a resposta na mesma transação do banco, com TTL de 24h. Se a mesma requisição chegar duplicada ou em paralelo, a API devolve o resultado original sem processar novamente.
- **Regras garantidas no banco:** constraints como saldo não negativo, valor maior que zero, documento único e índice composto para o extrato ficam no PostgreSQL via Flyway em [V1__init_schema.sql](src/main/resources/db/migration/V1__init_schema.sql), com o Hibernate apenas validando o schema.
- **Erros padronizados:** o tratamento centralizado no [GlobalExceptionHandler.java](src/main/java/com/payledger/exception/GlobalExceptionHandler.java) retorna erros no formato `ProblemDetail`, seguindo a RFC 7807.

## Fluxo das transações

```mermaid
flowchart LR
    Client["Cliente REST"] -->|"POST + Idempotency-Key"| Controller["TransactionController"]
    Controller --> Idem["IdempotencyService - SHA-256 + TX"]
    Idem -->|"Replay: mesmo hash"| Cached["Resposta salva em JSONB"]
    Idem -->|"Conflito: hash diferente"| Conflict["422 ProblemDetail"]
    Idem -->|"Nova chave"| TxSvc["TransactionService"]
    TxSvc -->|"FOR UPDATE: min UUID -> max UUID"| Accounts[("PostgreSQL: accounts")]
    TxSvc -->|"INSERT imutavel"| TxTable[("transactions & ledger_entries")]
    TxSvc -->|"INSERT"| IdemTable[("idempotency_keys")]
```

## Endpoints

A documentação interativa via Swagger UI fica disponível em `http://localhost:8080/swagger-ui.html`, e a spec OpenAPI em JSON em `/v3/api-docs`.

| Método | Rota | Header obrigatório | Descrição |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/accounts` | - | Cria uma conta ativa com saldo `0.00` e retorna `201 Created` |
| `GET` | `/api/v1/accounts/{id}` | - | Consulta os dados e o saldo atual da conta |
| `GET` | `/api/v1/accounts/{id}/statement` | - | Extrato paginado com filtros `page`, `size`, `from` e `to` em ISO-8601, do mais recente ao mais antigo |
| `POST` | `/api/v1/transactions/deposit` | `Idempotency-Key` | Faz um depósito e registra `CREDIT` no ledger |
| `POST` | `/api/v1/transactions/withdraw` | `Idempotency-Key` | Faz um saque validando saldo, retornando `422` se insuficiente, e registra `DEBIT` |
| `POST` | `/api/v1/transactions/transfer` | `Idempotency-Key` | Transfere entre duas contas com lock ordenado por UUID |
| `POST` | `/api/v1/transactions/{id}/reverse` | `Idempotency-Key` | Estorna uma transação concluída com lançamentos inversos, retornando `409` se já estornada |

### Exemplos rápidos com curl

```bash
# 1. Criar conta
curl -s -X POST http://localhost:8080/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{"ownerName":"Maria Silva","document":"12345678901"}'

# 2. Fazer depósito idempotente
curl -s -X POST http://localhost:8080/api/v1/transactions/deposit \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: dep-0001" \
  -d '{"accountId":"<ACCOUNT_ID>","amount":250.00,"description":"Depósito inicial"}'

# 3. Consultar extrato paginado
curl -s "http://localhost:8080/api/v1/accounts/<ACCOUNT_ID>/statement?page=0&size=20&from=2026-01-01T00:00:00Z"
```

## Como rodar localmente

### Pré-requisitos
- Java 21+
- Docker e Docker Compose

### Opção 1: Banco no Docker + API local

```bash
# Sobe o PostgreSQL 16
docker compose up -d

# Roda a API e aplica as migrations do Flyway automaticamente
./mvnw spring-boot:run
```

> Se a porta `5432` já estiver em uso, suba com `DB_PORT=5434 docker compose up -d` e rode a API com `DB_URL=jdbc:postgresql://localhost:5434/payledger ./mvnw spring-boot:run`.

### Opção 2: Tudo no Docker

```bash
docker compose --profile full up -d --build
```

## Testes

Os testes cobrem serviços com JUnit 5 e Mockito, controllers com `@WebMvcTest` e integração e concorrência contra um PostgreSQL 16 real via Testcontainers:

```bash
./mvnw test
```

Para rodar compilação, testes e empacotamento:

```bash
./mvnw verify
```

### Cenários de concorrência testados
- **Saques simultâneos:** 10 threads tentando sacar `20.00` de uma conta com `100.00` em `ConcurrencyIntegrationTest`. Apenas 5 passam com `201`, 5 falham com `422` por saldo insuficiente e o saldo fecha em `0.00`.
- **Transferências cruzadas:** 20 transferências simultâneas alternando `A -> B` e `B -> A` em `ConcurrencyIntegrationTest`. Todas completam com `201`, sem deadlock e mantendo o saldo total intacto.
- **Estorno duplicado:** 5 threads tentando estornar a mesma transação ao mesmo tempo em `ConcurrencyIntegrationTest`. Apenas 1 completa com `201` e as outras 4 recebem `409 Conflict`.
- **Idempotência sob concorrência:** 5 requisições simultâneas com a mesma `Idempotency-Key` em `IdempotencyIntegrationTest` resultam em apenas uma transação gravada, sem duplicar saldo ou ledger.

## Documentação adicional

- [ARCHITECTURE.md](ARCHITECTURE.md): detalhes da modelagem de dados e das regras de negócio do projeto.
