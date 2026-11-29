package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.CreateUserRequest;
import com.example.springapp.dto.PasswordUpdateRequest;
import com.example.springapp.dto.UpdateUserRequest;
import com.example.springapp.dto.UserResponse;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UsersServiceTest {

    @Mock
    UsersRepo usersRepo;

    PasswordService passwords = TestFixtures.PASSWORDS;
    UsersService service;

    final AuthUser admin = TestFixtures.caller("admin", "ADMIN");
    final AuthUser manager = TestFixtures.caller("manager", "MANAGER");
    final AuthUser customer = TestFixtures.caller("customer", "CUSTOMER");
    final AuthUser orderService = TestFixtures.caller("order-service", "SERVICE");

    @BeforeEach
    void setUp() {
        service = new UsersService(usersRepo, passwords);
    }

    private Users stored(String id, Role role, String password) {
        Users u = TestFixtures.user(id, role, password, true);
        when(usersRepo.findStoredById(id)).thenReturn(Optional.of(u));
        return u;
    }

    // ------------------------------------------------------------------ password change rules

    @Test
    void selfPasswordChangeRequiresTheCurrentPassword() {
        stored("customer", Role.CUSTOMER, "Customer@123");

        assertThatThrownBy(() -> service.changePassword(customer, "customer",
                new PasswordUpdateRequest(null, "NewSecret@1")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Current password");
    }

    @Test
    void selfPasswordChangeWithWrongCurrentPasswordIs400() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");
        String before = u.getPassword();

        assertThatThrownBy(() -> service.changePassword(customer, "customer",
                new PasswordUpdateRequest("Wrong@123", "NewSecret@1")))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Current password is incorrect");
        assertThat(u.getPassword()).isEqualTo(before);
    }

    @Test
    void selfPasswordChangeStoresNewBcryptHash() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");

        service.changePassword(customer, "customer", new PasswordUpdateRequest("Customer@123", "NewSecret@1"));

        assertThat(PasswordService.isBcryptHash(u.getPassword())).isTrue();
        assertThat(passwords.verify("NewSecret@1", u.getPassword())).isEqualTo(PasswordService.Match.MATCH);
    }

    @Test
    void newPasswordMustDifferFromCurrent() {
        stored("customer", Role.CUSTOMER, "Customer@123");

        assertThatThrownBy(() -> service.changePassword(customer, "customer",
                new PasswordUpdateRequest("Customer@123", "Customer@123")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("different");
    }

    @Test
    void newPasswordShorterThan8IsRejected() {
        assertThatThrownBy(() -> service.changePassword(customer, "customer",
                new PasswordUpdateRequest("Customer@123", "short1")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("between 8 and 72");
    }

    @Test
    void adminMayResetAnotherUsersPasswordWithoutTheOldOne() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");

        service.changePassword(admin, "customer", new PasswordUpdateRequest(null, "Reset@1234"));

        assertThat(passwords.verify("Reset@1234", u.getPassword())).isEqualTo(PasswordService.Match.MATCH);
    }

    @Test
    void adminChangingOwnPasswordStillNeedsTheOldOne() {
        stored("admin", Role.ADMIN, "Admin@123");

        assertThatThrownBy(() -> service.changePassword(admin, "admin", new PasswordUpdateRequest(null, "Admin@456")))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void adminCannotBypassOwnAccountRulesViaCaseVariantOfId() {
        Users self = TestFixtures.user("admin", Role.ADMIN, "Admin@123", true);
        when(usersRepo.findStoredById("ADMIN")).thenReturn(Optional.of(self)); // MySQL is case-insensitive

        assertThatThrownBy(() -> service.changePassword(admin, "ADMIN", new PasswordUpdateRequest(null, "Admin@456")))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.delete(admin, "ADMIN")).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.changeStatus(admin, "ADMIN", false)).isInstanceOf(ConflictException.class);
    }

    @Test
    void nonAdminCannotChangeSomeoneElsesPassword() {
        assertThatThrownBy(() -> service.changePassword(manager, "customer",
                new PasswordUpdateRequest("Customer@123", "Hacked@123")))
                .isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(usersRepo);
    }

    @Test
    void legacyPlainTextCurrentPasswordIsAcceptedForChange() {
        Users u = new Users("legacy", "Legacy", "legacy@scm.local", "oldplain1", Role.CUSTOMER);
        when(usersRepo.findStoredById("legacy")).thenReturn(Optional.of(u));

        service.changePassword(TestFixtures.caller("legacy", "CUSTOMER"), "legacy",
                new PasswordUpdateRequest("oldplain1", "NewSecret@1"));

        assertThat(PasswordService.isBcryptHash(u.getPassword())).isTrue();
    }

    // ------------------------------------------------------------------ read / update authorization

    @Test
    void customerCannotReadAnotherUserAndLookupIsNotPerformed() {
        assertThatThrownBy(() -> service.get(customer, "manager")).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(usersRepo);
    }

    @Test
    void customerCanReadSelfAndManagerCanReadOthers() {
        stored("customer", Role.CUSTOMER, "Customer@123");

        assertThat(service.get(customer, "customer").id()).isEqualTo("customer");
        assertThat(service.get(manager, "customer").id()).isEqualTo("customer");
    }

    @Test
    void readingMissingUserIs404() {
        when(usersRepo.findStoredById("nobody")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(admin, "nobody")).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void selfCanUpdateNameAndEmailButNotRoleOrStatus() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");
        when(usersRepo.existsByEmailIgnoreCaseAndIdNot("new@scm.local", "customer")).thenReturn(false);

        UserResponse res = service.update(customer, "customer",
                new UpdateUserRequest("  New Name ", "NEW@scm.local", "CUSTOMER", true));
        assertThat(res.fullName()).isEqualTo("New Name");
        assertThat(res.email()).isEqualTo("new@scm.local");

        assertThatThrownBy(() -> service.update(customer, "customer", new UpdateUserRequest(null, null, "ADMIN", null)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.update(customer, "customer", new UpdateUserRequest(null, null, null, false)))
                .isInstanceOf(ForbiddenException.class);
        assertThat(u.getRole()).isEqualTo(Role.CUSTOMER);
        assertThat(u.active()).isTrue();
    }

    @Test
    void managerCannotUpdateAnotherUser() {
        assertThatThrownBy(() -> service.update(manager, "customer", new UpdateUserRequest("X", null, null, null)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void updateToEmailOfAnotherAccountIs409() {
        stored("customer", Role.CUSTOMER, "Customer@123");
        when(usersRepo.existsByEmailIgnoreCaseAndIdNot("manager@scm.local", "customer")).thenReturn(true);

        assertThatThrownBy(() -> service.update(customer, "customer",
                new UpdateUserRequest(null, "manager@scm.local", null, null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void adminCanChangeRoleAndStatusThroughUpdate() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");

        service.update(admin, "customer", new UpdateUserRequest(null, null, "finance", false));

        assertThat(u.getRole()).isEqualTo(Role.FINANCE);
        assertThat(u.getType()).isEqualTo("finance");
        assertThat(u.active()).isFalse();
    }

    // ------------------------------------------------------------------ admin safety rules

    @Test
    void adminCannotDeleteThemselves() {
        stored("admin", Role.ADMIN, "Admin@123");

        assertThatThrownBy(() -> service.delete(admin, "admin"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("own account");
        verify(usersRepo, never()).delete(any(Users.class));
    }

    @Test
    void adminCannotDeactivateThemselves() {
        stored("admin", Role.ADMIN, "Admin@123");

        assertThatThrownBy(() -> service.changeStatus(admin, "admin", false))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.update(admin, "admin", new UpdateUserRequest(null, null, null, false)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void lastActiveAdminCannotBeDemotedDeactivatedOrDeleted() {
        Users other = stored("admin2", Role.ADMIN, "Admin2@123");
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(other));

        assertThatThrownBy(() -> this.service.changeRole(admin, "admin2", "MANAGER"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("At least one active ADMIN");
        assertThatThrownBy(() -> this.service.changeStatus(admin, "admin2", false))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> this.service.delete(admin, "admin2"))
                .isInstanceOf(ConflictException.class);
        assertThat(other.getRole()).isEqualTo(Role.ADMIN);
        assertThat(other.active()).isTrue();
    }

    @Test
    void adminCanBeDemotedWhenAnotherActiveAdminRemains() {
        Users admin2 = stored("admin2", Role.ADMIN, "Admin2@123");
        Users self = TestFixtures.user("admin", Role.ADMIN, "Admin@123", true);
        when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(self, admin2));

        assertThat(service.changeRole(admin, "admin2", "MANAGER").role()).isEqualTo(Role.MANAGER);
    }

    /** SEC-1: DELETE retires the account in place; the row (and so the username) stays. */
    @Test
    void deleteRetiresTheAccountInsteadOfRemovingIt() {
        Users u = stored("supplier1", Role.SUPPLIER, "Supplier@123");
        u.setSupplierId("SUP-1001");
        u.setFailedLoginAttempts(3);
        u.setLockedUntil(TestFixtures.NOW.plusSeconds(60));

        service.delete(admin, "supplier1");

        verify(usersRepo, never()).delete(any(Users.class));
        verify(usersRepo, never()).deleteById(any());
        assertThat(u.getId()).isEqualTo("supplier1");
        assertThat(u.retired()).isTrue();
        assertThat(u.getDeletedAt()).isNotNull();
        assertThat(u.active()).isFalse();
        assertThat(u.getEmail()).as("the e-mail address is freed").startsWith("deleted+").endsWith("@invalid")
                .isNotEqualTo("supplier1@scm.local");
        assertThat(PasswordService.isBcryptHash(u.getPassword())).isTrue();
        assertThat(passwords.verify("Supplier@123", u.getPassword())).isEqualTo(PasswordService.Match.NO_MATCH);
        assertThat(u.getSupplierId()).isNull();
        assertThat(u.getFailedLoginAttempts()).isZero();
        assertThat(u.getLockedUntil()).isNull();
        assertThat(u.getRole()).as("kept for the record").isEqualTo(Role.SUPPLIER);
    }

    @Test
    void retiredEmailPlaceholdersAreUnique() {
        Users a = TestFixtures.user("a1", Role.CUSTOMER, "Secret@123", true);
        Users b = TestFixtures.user("b1", Role.CUSTOMER, "Secret@123", true);
        a.retire(TestFixtures.NOW, "x");
        b.retire(TestFixtures.NOW, "x");

        assertThat(a.getEmail()).isNotEqualTo(b.getEmail());
        assertThat(a.getEmail().length()).isLessThanOrEqualTo(255);
    }

    /** A retired account is gone for every endpoint: 404 exactly like an id nobody ever held. */
    @Test
    void aRetiredAccountIsNotFoundAnywhere() {
        Users gone = TestFixtures.user("gone", Role.CUSTOMER, "Secret@123", true);
        gone.retire(TestFixtures.NOW, passwords.hash("Unusable@123"));
        when(usersRepo.findStoredById("gone")).thenReturn(Optional.of(gone));
        AuthUser self = TestFixtures.caller("gone", "CUSTOMER");

        assertThatThrownBy(() -> service.get(manager, "gone")).isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("User not found: gone");
        assertThatThrownBy(() -> service.get(orderService, "gone")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.get(self, "gone")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.update(admin, "gone", new UpdateUserRequest(null, null, null, true)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.changeRole(admin, "gone", "MANAGER"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.changeStatus(admin, "gone", true))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.changePassword(admin, "gone", new PasswordUpdateRequest(null, "Reset@1234")))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.delete(admin, "gone")).isInstanceOf(ResourceNotFoundException.class);
        assertThat(gone.active()).as("never re-enabled").isFalse();
    }

    /**
     * SEC-1 end to end against a table that compares usernames case-insensitively, as MySQL does: after DELETE the
     * username is taken for good in any casing (signup and POST /users give 409) while its e-mail is free again.
     */
    @Test
    void aDeletedUsernameStaysTakenInAnyCasingAndItsEmailIsFreed() {
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        when(usersRepo.findStoredById(anyString())).thenAnswer(inv -> bob.getId()
                .equalsIgnoreCase(inv.getArgument(0)) ? Optional.of(bob) : Optional.empty());
        when(usersRepo.existsById(anyString())).thenAnswer(inv -> bob.getId().equalsIgnoreCase(inv.getArgument(0)));
        when(usersRepo.existsByEmailIgnoreCase(anyString()))
                .thenAnswer(inv -> bob.getEmail().equalsIgnoreCase(inv.getArgument(0)));
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        service.delete(admin, "BOB");

        for (String id : List.of("bob", "BOB", "Bob")) {
            assertThatThrownBy(() -> service.registerAccount(id, "Heir", "heir@example.com", "Secret@123",
                    Role.CUSTOMER, true))
                    .as(id).isInstanceOf(ConflictException.class).hasMessage("Username '" + id + "' is already taken");
            assertThatThrownBy(() -> service.create(new CreateUserRequest(id, "Heir", "heir@example.com",
                    "Secret@123", "CUSTOMER", true)))
                    .as(id).isInstanceOf(ConflictException.class).hasMessage("Username '" + id + "' is already taken");
            assertThatThrownBy(() -> service.get(admin, id)).as(id).isInstanceOf(ResourceNotFoundException.class);
        }
        verify(usersRepo, never()).saveAndFlush(any());

        UserResponse robert = service.create(new CreateUserRequest("robert", "Robert", "BOB@scm.local", "Secret@123",
                "CUSTOMER", true));
        assertThat(robert.email()).isEqualTo("bob@scm.local");
    }

    /** P1: every user JSON carries the username as stored, whatever casing the request used. */
    @Test
    void responsesCarryTheStoredUsernameWhateverCasingWasRequested() {
        Users bob = TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true);
        when(usersRepo.findStoredById(anyString())).thenAnswer(inv -> bob.getId()
                .equalsIgnoreCase(inv.getArgument(0)) ? Optional.of(bob) : Optional.empty());
        lenient().when(usersRepo.lockActiveByRole(Role.ADMIN)).thenReturn(List.of());
        AuthUser bobItself = TestFixtures.caller("bob", "CUSTOMER");

        assertThat(service.get(manager, "BOB").id()).isEqualTo("bob");
        assertThat(service.get(orderService, "Bob").id()).isEqualTo("bob");
        assertThat(service.get(bobItself, "BOB").id()).as("a case variant of the own id is self").isEqualTo("bob");
        assertThat(service.update(bobItself, "BOB", new UpdateUserRequest("Bobby", null, null, null)).id())
                .isEqualTo("bob");
        assertThat(service.update(admin, "bOB", new UpdateUserRequest(null, null, null, null)).id()).isEqualTo("bob");
        assertThat(service.changeRole(admin, "BOB", "FINANCE").id()).isEqualTo("bob");
        assertThat(service.changeStatus(admin, "BOB", false).id()).isEqualTo("bob");
        verify(usersRepo, never()).findById(anyString());
    }

    @Test
    void isSelfIgnoresCaseLikeTheDatabase() {
        AuthUser bob = TestFixtures.caller("bob", "CUSTOMER");

        assertThat(UsersService.isSelf(bob, "bob")).isTrue();
        assertThat(UsersService.isSelf(bob, "BOB")).isTrue();
        assertThat(UsersService.isSelf(TestFixtures.caller("BOB", "CUSTOMER"), "bob")).isTrue();
        assertThat(UsersService.isSelf(bob, "bobby")).isFalse();
        assertThat(UsersService.isSelf(bob, null)).isFalse();
        assertThat(UsersService.isSelf(null, "bob")).isFalse();
    }

    /** A self-caller using another casing still has to prove the current password. */
    @Test
    void selfPasswordChangeViaACaseVariantStillNeedsTheOldPassword() {
        Users u = TestFixtures.user("customer", Role.CUSTOMER, "Customer@123", true);
        when(usersRepo.findStoredById("CUSTOMER")).thenReturn(Optional.of(u));

        assertThatThrownBy(() -> service.changePassword(customer, "CUSTOMER", new PasswordUpdateRequest(null,
                "NewSecret@1"))).isInstanceOf(BadRequestException.class).hasMessageContaining("Current password");
        service.changePassword(customer, "CUSTOMER", new PasswordUpdateRequest("Customer@123", "NewSecret@1"));
        assertThat(passwords.verify("NewSecret@1", u.getPassword())).isEqualTo(PasswordService.Match.MATCH);
    }

    @Test
    void roleServiceCannotBeAssigned() {
        assertThatThrownBy(() -> service.changeRole(admin, "customer", "SERVICE"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create(new CreateUserRequest("svc", "Svc", "svc@scm.local", "Secret@123",
                "SERVICE", true))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void adminCanLinkASupplierAccountOnCreateAndUpdate() {
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse created = service.create(new CreateUserRequest("acme", "Acme Ltd", "acme@scm.local",
                "Secret@123", "SUPPLIER", true, "SUP-1001"));
        assertThat(created.supplierId()).isEqualTo("SUP-1001");

        Users acme = TestFixtures.user("acme", Role.SUPPLIER, "Secret@123", true);
        when(usersRepo.findStoredById("acme")).thenReturn(Optional.of(acme));
        UpdateUserRequest relink = new UpdateUserRequest(null, null, null, null, "SUP-2002");
        assertThat(service.update(admin, "acme", relink).supplierId()).isEqualTo("SUP-2002");
        UpdateUserRequest clear = new UpdateUserRequest(null, null, null, null, "");
        assertThat(service.update(admin, "acme", clear).supplierId()).isNull();
    }

    @Test
    void supplierIdIsOnlyForSupplierAccountsAndOnlySetByAdmins() {
        assertThatThrownBy(() -> service.create(new CreateUserRequest("cust2", "Cust", "cust2@scm.local",
                "Secret@123", "CUSTOMER", true, "SUP-1001"))).isInstanceOf(BadRequestException.class);

        Users acme = TestFixtures.user("acme", Role.SUPPLIER, "Secret@123", true);
        when(usersRepo.findStoredById("acme")).thenReturn(Optional.of(acme));
        AuthUser self = TestFixtures.caller("acme", "SUPPLIER");
        assertThatThrownBy(() -> service.update(self, "acme", new UpdateUserRequest(null, null, null, null,
                "SUP-9999"))).isInstanceOf(ForbiddenException.class);
        assertThat(acme.getSupplierId()).isNull();
    }

    @Test
    void adminCreateAcceptsAnyAssignableRole() {
        when(usersRepo.saveAndFlush(any(Users.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse res = service.create(new CreateUserRequest("wh2", "Warehouse Two", "wh2@scm.local",
                "Secret@123", "warehouse_staff", null));

        assertThat(res.role()).isEqualTo(Role.WAREHOUSE_STAFF);
        assertThat(res.type()).isEqualTo("warehouse_staff");
        assertThat(res.isActive()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPagesInTheDatabaseSortedById() {
        when(usersRepo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        service.list("supplier", "acme", 3, UsersService.MAX_PAGE_SIZE);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(usersRepo).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(3);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(100);
        assertThat(pageable.getValue().getSort().getOrderFor("id")).isNotNull();
    }

    /** CC-8: bad paging is a 400 (Paging.of), never a 500 from an offset overflow. */
    @Test
    void listRejectsInvalidPagingWith400() {
        assertThatThrownBy(() -> service.list(null, null, -1, 20)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.list(null, null, 0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.list(null, null, 0, 101)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.list(null, null, Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(usersRepo);
    }

    /** SEC-1: the listing filters retired accounts out in the database (deleted_at is null). */
    @Test
    @SuppressWarnings("unchecked")
    void listLeavesRetiredAccountsOut() {
        when(usersRepo.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        service.list(null, null, 0, 20);

        ArgumentCaptor<Specification<Users>> spec = ArgumentCaptor.forClass(Specification.class);
        verify(usersRepo).findAll(spec.capture(), any(Pageable.class));
        Root<Users> root = mock(Root.class);
        Path<Object> deletedAt = mock(Path.class);
        when(root.get("deletedAt")).thenReturn(deletedAt);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        spec.getValue().toPredicate(root, mock(CriteriaQuery.class), cb);
        verify(cb).isNull(deletedAt);
    }

    @Test
    void listRejectsUnknownRole() {
        assertThatThrownBy(() -> service.list("WIZARD", null, 0, 20)).isInstanceOf(BadRequestException.class);
    }

    // ------------------------------------------------------------------ SERVICE tokens (C4 / SEC-2)

    @Test
    void serviceTokenCanReadAnyAccountWithItsRoleAndActiveFlag() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");
        u.setIsActive(false);

        UserResponse res = service.get(orderService, "customer");

        assertThat(res.id()).isEqualTo("customer");
        assertThat(res.role()).isEqualTo(Role.CUSTOMER);
        assertThat(res.isActive()).isFalse();
    }

    @Test
    void serviceTokenCannotChangeAnyAccount() {
        assertThatThrownBy(() -> service.update(orderService, "customer", new UpdateUserRequest("X", null, null, null)))
                .isInstanceOf(ForbiddenException.class).hasMessage(UsersService.SERVICE_CANNOT_CHANGE_USERS);
        assertThatThrownBy(() -> service.update(orderService, "customer", new UpdateUserRequest(null, null, "ADMIN", true)))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.changePassword(orderService, "customer",
                new PasswordUpdateRequest(null, "Hacked@1234"))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.changeRole(orderService, "customer", "ADMIN"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.changeStatus(orderService, "customer", false))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.delete(orderService, "customer")).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(usersRepo);
    }

    /** A SERVICE token's subject is the service name; an account with that name is still not "self". */
    @Test
    void serviceTokenCannotChangeTheAccountNamedLikeTheService() {
        assertThatThrownBy(() -> service.update(orderService, "order-service",
                new UpdateUserRequest(null, "mine@example.com", null, null))).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.changePassword(orderService, "order-service",
                new PasswordUpdateRequest("whatever1", "Hacked@1234"))).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(usersRepo);
    }

    // ------------------------------------------------------------------ supplier-id namespace (C4 / SEC-1)

    @Test
    void adminCreateRejectsUsernamesInTheSupplierIdNamespace() {
        for (String id : List.of("SUP-1003", "sup-1003", "sUp-x")) {
            assertThatThrownBy(() -> service.create(new CreateUserRequest(id, "Acme", id + "@example.com",
                    "Secret@123", "SUPPLIER", true, "SUP-1003")))
                    .as(id)
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Usernames starting with 'SUP-' are reserved for supplier accounts");
        }
        verify(usersRepo, never()).saveAndFlush(any());
    }

    // ------------------------------------------------------------------ lockout reset (SEC-5)

    @Test
    void passwordResetClearsTheLoginLockout() {
        Users u = stored("customer", Role.CUSTOMER, "Customer@123");
        u.setFailedLoginAttempts(7);
        u.setLockedUntil(TestFixtures.NOW.plusSeconds(300));

        service.changePassword(admin, "customer", new PasswordUpdateRequest(null, "Reset@1234"));

        assertThat(u.getFailedLoginAttempts()).isZero();
        assertThat(u.getLockedUntil()).isNull();
    }
}
