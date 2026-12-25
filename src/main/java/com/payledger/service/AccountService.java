package com.payledger.service;

import com.payledger.domain.entity.Account;
import com.payledger.domain.enums.AccountStatus;
import com.payledger.dto.AccountResponse;
import com.payledger.dto.CreateAccountRequest;
import com.payledger.exception.AccountNotFoundException;
import com.payledger.exception.DuplicateDocumentException;
import com.payledger.repository.AccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountService {

    private final AccountRepository accountRepository;

    @Transactional
    public AccountResponse createAccount(CreateAccountRequest request) {
        String trimmedOwnerName = request.ownerName().trim();
        String document = request.document();

        if (accountRepository.existsByDocument(document)) {
            throw new DuplicateDocumentException(document);
        }

        Account account = Account.builder()
                .ownerName(trimmedOwnerName)
                .document(document)
                .balance(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .status(AccountStatus.ACTIVE)
                .build();

        Account savedAccount = accountRepository.save(account);
        return AccountResponse.from(savedAccount);
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccountById(UUID id) {
        Account account = accountRepository.findById(id)
                .orElseThrow(() -> new AccountNotFoundException(id));
        return AccountResponse.from(account);
    }
}
