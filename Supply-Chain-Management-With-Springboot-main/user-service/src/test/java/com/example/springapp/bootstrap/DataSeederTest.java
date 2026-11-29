package com.example.springapp.bootstrap;

import com.example.springapp.config.BootstrapAdmin;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import com.example.springapp.service.PasswordService;
import com.example.springapp.service.UsersService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataSeederTest {

    @Mock
    UsersRepo usersRepo;
    @Mock
    PlatformTransactionManager transactionManager;

    final PasswordService passwords = new PasswordService(new BCryptPasswordEncoder(4));
    final BootstrapAdmin admin = new BootstrapAdmin("admin", "admin@scm.local", "Admin@123");

    @BeforeEach
    void transactions() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    /** Test seed file content: one account per role, the supplier login linked to a supplier record. */
    static final List<SeedUser> SEED_USERS = List.of(
            new SeedUser("manager", "Test Manager", "manager@example.test", Role.MANAGER, "Manager@123", null),
            new SeedUser("supplier", "Test Supplier", "supplier@example.test", Role.SUPPLIER, "Supplier@123",
                    "SUP-1001"),
            new SeedUser("customer", "Test Customer", "customer@example.test", Role.CUSTOMER, "Customer@123", null));

    private DataSeeder seeder(boolean withSeedUsers) {
        return new DataSeeder(usersRepo, new UsersService(usersRepo, passwords), transactionManager, admin,
                withSeedUsers ? SEED_USERS : List.of());
    }

    private Users account(String id, Role role, boolean active) {
        Users u = new Users(id, id + " name", id + "@example.com", passwords.hash("Secret@123"), role);
        u.setIsActive(active);
        return u;
    }

    @Test
    void seedsBeforeTheWebServerStartsInsideOneTransaction() {
        DataSeeder seeder = seeder(false);
        Users bootstrap = account("admin", Role.ADMIN, true);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(bootstrap));

        // a SmartInitializingSingleton runs before the embedded server opens its port; runners run after it
        assertThat(seeder).isInstanceOf(SmartInitializingSingleton.class)
                .isNotInstanceOf(CommandLineRunner.class)
                .isNotInstanceOf(ApplicationRunner.class);
        seeder.afterSingletonsInstantiated();

        verify(transactionManager).getTransaction(any());
        verify(transactionManager).commit(any());
    }

    @Test
    void createsTheBootstrapAdminOnAnEmptyDatabase() {
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.empty());
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(account("admin", Role.ADMIN, true)));

        seeder(false).afterSingletonsInstantiated();

        ArgumentCaptor<Users> created = ArgumentCaptor.forClass(Users.class);
        verify(usersRepo).saveAndFlush(created.capture());
        assertThat(created.getValue().getId()).isEqualTo("admin");
        assertThat(created.getValue().getRole()).isEqualTo(Role.ADMIN);
        assertThat(created.getValue().getEmail()).isEqualTo("admin@scm.local");
        assertThat(created.getValue().active()).isTrue();
        assertThat(passwords.verify("Admin@123", created.getValue().getPassword()))
                .isEqualTo(PasswordService.Match.MATCH);
    }

    /** SEC-12: an account that took the admin username (e.g. via public signup) is never promoted. */
    @Test
    void neverPromotesANonAdminAccountHoldingTheAdminUsernameAndFailsStartup() {
        Users squatter = account("admin", Role.CUSTOMER, true);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(squatter));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());

        assertThatThrownBy(() -> seeder(false).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("non-ADMIN");

        assertThat(squatter.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(squatter.getType()).isEqualTo("customer");
        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verify(usersRepo, never()).saveAndFlush(any());
    }

    @Test
    void leavesANonAdminHolderAloneWhileAnotherAdminIsActive() {
        Users holder = account("admin", Role.MANAGER, true);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(holder));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(account("root", Role.ADMIN, true)));

        seeder(false).afterSingletonsInstantiated();

        assertThat(holder.getRole()).isEqualTo(Role.MANAGER);
        verify(transactionManager).commit(any());
    }

    @Test
    void reEnablesADeactivatedBootstrapAdminWhenNoActiveAdminRemains() {
        Users bootstrap = account("admin", Role.ADMIN, false);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());

        seeder(false).afterSingletonsInstantiated();

        assertThat(bootstrap.active()).isTrue();
        assertThat(bootstrap.getRole()).isEqualTo(Role.ADMIN);
    }

    @Test
    void legacyAdminRowIsBackfilledAndThenRestored() {
        Users legacy = new Users("admin", "Old Admin", "admin@scm.local", "plain-admin-pw", null);
        legacy.setType("administrator");
        legacy.setIsActive(false);
        when(usersRepo.findByRoleIsNull()).thenReturn(List.of(legacy));
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(legacy)); // same managed instance
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());

        seeder(false).afterSingletonsInstantiated();

        assertThat(legacy.getRole()).isEqualTo(Role.ADMIN);
        assertThat(legacy.active()).isTrue();
    }

    /** SEC-1: a deleted (retired) bootstrap admin is never re-enabled, re-created or promoted; start-up goes on. */
    @Test
    void neverReEnablesADeletedBootstrapAdmin() {
        Users retired = account("admin", Role.ADMIN, true);
        retired.retire(Instant.parse("2026-11-16T10:00:00Z"), passwords.hash("Unusable@123"));
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(retired));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());

        seeder(false).afterSingletonsInstantiated();

        assertThat(retired.active()).isFalse();
        assertThat(retired.retired()).isTrue();
        verify(usersRepo, never()).saveAndFlush(any());
        verify(transactionManager).commit(any());
    }

    /** The lookup returns the stored casing: ADMIN_USERNAME=Admin still finds (and re-enables) the "admin" row. */
    @Test
    void findsTheBootstrapAdminInAnyCasing() {
        Users bootstrap = account("admin", Role.ADMIN, false);
        when(usersRepo.findStoredById("Admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());
        DataSeeder seeder = new DataSeeder(usersRepo, new UsersService(usersRepo, passwords), transactionManager,
                new BootstrapAdmin("Admin", "admin@scm.local", "Admin@123"), List.of());

        seeder.afterSingletonsInstantiated();

        assertThat(bootstrap.active()).isTrue();
        verify(usersRepo, never()).findById(any());
        verify(usersRepo, never()).saveAndFlush(any());
    }

    @Test
    void theLegacyBackfillNeverReActivatesARetiredRow() {
        Users legacy = new Users("old", "Old", "old@example.com", "plain-pw", null);
        legacy.setType("customer");
        legacy.retire(Instant.parse("2026-11-16T10:00:00Z"), passwords.hash("Unusable@123"));
        legacy.setIsActive(null); // e.g. a row edited by hand
        Users bootstrap = account("admin", Role.ADMIN, true);
        when(usersRepo.findByRoleIsNull()).thenReturn(List.of(legacy));
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(bootstrap));

        seeder(false).afterSingletonsInstantiated();

        assertThat(legacy.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(legacy.getIsActive()).isNull();
        assertThat(legacy.retired()).isTrue();
    }

    /** A deleted demo user keeps its username: it is skipped, never re-created or re-enabled. */
    @Test
    void neverRecreatesADeletedDemoUser() {
        Users bootstrap = account("admin", Role.ADMIN, true);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(bootstrap));
        // the retired "customer" row still exists (only its e-mail was replaced by a placeholder)
        when(usersRepo.existsById(any())).thenAnswer(inv -> "customer".equals(inv.getArgument(0)));
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        seeder(true).afterSingletonsInstantiated();

        ArgumentCaptor<Users> created = ArgumentCaptor.forClass(Users.class);
        verify(usersRepo, times(SEED_USERS.size() - 1)).saveAndFlush(created.capture());
        assertThat(created.getAllValues()).extracting(Users::getId).doesNotContain("customer");
    }

    @Test
    void seedsDemoUsersAndLinksTheDemoSupplierLogin() {
        Users bootstrap = account("admin", Role.ADMIN, true);
        when(usersRepo.findStoredById("admin")).thenReturn(Optional.of(bootstrap));
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(bootstrap));
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        seeder(true).afterSingletonsInstantiated();

        ArgumentCaptor<Users> created = ArgumentCaptor.forClass(Users.class);
        verify(usersRepo, times(SEED_USERS.size())).saveAndFlush(created.capture());
        Users supplier = created.getAllValues().stream().filter(u -> u.getId().equals("supplier")).findFirst()
                .orElseThrow();
        assertThat(supplier.getSupplierId()).isEqualTo("SUP-1001");
    }

    @Test
    void noSeedFileMeansNoSeedUsers() {
        assertThat(SeedUser.load(new ObjectMapper(), "")).isEmpty();
        assertThat(SeedUser.load(new ObjectMapper(), null)).isEmpty();
    }

    @Test
    void loadsSeedUsersFromAJsonFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("users.json");
        Files.writeString(file, """
                [{"username":"finance","fullName":"F","email":"f@example.test","role":"FINANCE","password":"Finance@123"}]
                """);
        assertThat(SeedUser.load(new ObjectMapper(), file.toString()))
                .containsExactly(new SeedUser("finance", "F", "f@example.test", Role.FINANCE, "Finance@123", null));
    }

    @Test
    void aMissingOrIncompleteSeedFileStopsStartup(@TempDir Path dir) throws Exception {
        assertThatThrownBy(() -> SeedUser.load(new ObjectMapper(), dir.resolve("missing.json").toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not found");
        Path file = dir.resolve("bad.json");
        Files.writeString(file, "[{\"username\":\"x\",\"role\":\"FINANCE\"}]");
        assertThatThrownBy(() -> SeedUser.load(new ObjectMapper(), file.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("required");
    }

    @Test
    void anUnconfiguredBootstrapAdminStopsStartup() {
        assertThatThrownBy(() -> new BootstrapAdmin("admin", "", "x"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ADMIN_EMAIL");
    }
}
