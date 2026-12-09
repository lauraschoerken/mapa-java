package com.mapapersonal.service.impl;

import com.mapapersonal.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Locale;

@Service
@Transactional
public class InvitationService {
    public record GroupInvitation(Long id, String name, String ownerName, long memberCount) {}
    public record Inbox(List<ListService.Invitation> lists, List<GroupInvitation> groups) {}
    public record GroupMember(Long userId, String name, boolean owner) {}
    public record PendingInvite(Long userId, String email, String name) {}
    public record GroupDetails(List<GroupMember> members, List<PendingInvite> pending, List<ListService.GroupList> lists) {}
    private final JdbcTemplate db;
    private final UserRepository users;
    private final ListService lists;
    public InvitationService(JdbcTemplate db, UserRepository users, ListService lists) { this.db = db; this.users = users; this.lists = lists; }
    private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    private Long user(String email) { return users.findByEmail(email).orElseThrow(this::missing).id; }
    private void member(Long groupId, Long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id=?", Long.class, groupId, userId) != 1) throw missing();
    }
    private void owner(Long groupId, Long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM review_groups WHERE id=? AND owner_id=?", Long.class, groupId, userId) != 1) throw missing();
    }
    public Inbox inbox(String email) {
        Long userId = user(email);
        return new Inbox(lists.invitations(email), db.query("""
            SELECT g.id,g.name,o.display_name,(SELECT COUNT(*) FROM group_members m WHERE m.group_id=g.id)
            FROM group_invitations i JOIN review_groups g ON g.id=i.group_id JOIN app_users o ON o.id=g.owner_id
            WHERE i.user_id=? ORDER BY LOWER(g.name)
            """, (row, index) -> new GroupInvitation(row.getLong(1), row.getString(2), row.getString(3), row.getLong(4)), userId));
    }
    public void invite(String email, Long groupId, String invitee) {
        Long userId = user(email); owner(groupId, userId);
        Long recipient = users.findByEmail(invitee.trim().toLowerCase(Locale.ROOT))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No hay un usuario registrado con ese correo")).id;
        if (db.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id=?", Long.class, groupId, recipient) > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esa persona ya es miembro del grupo");
        if (db.queryForObject("SELECT COUNT(*) FROM group_invitations WHERE group_id=? AND user_id=?", Long.class, groupId, recipient) > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esa persona ya está invitada");
        db.update("INSERT INTO group_invitations(group_id,user_id) VALUES (?,?)", groupId, recipient);
    }
    public void respond(String email, Long groupId, boolean accept) {
        Long userId = user(email);
        if (db.update("DELETE FROM group_invitations WHERE group_id=? AND user_id=?", groupId, userId) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La invitación ya no está disponible");
        if (accept && db.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id=?", Long.class, groupId, userId) == 0)
            db.update("INSERT INTO group_members(group_id,user_id) VALUES (?,?)", groupId, userId);
    }
    public void cancel(String email, Long groupId, Long invitee) {
        owner(groupId, user(email));
        if (db.update("DELETE FROM group_invitations WHERE group_id=? AND user_id=?", groupId, invitee) != 1) throw missing();
    }
    public void removeMember(String email, Long groupId, Long memberId) {
        Long userId = user(email); owner(groupId, userId);
        if (memberId.equals(userId)) throw new ResponseStatusException(HttpStatus.CONFLICT, "El creador debe eliminar el grupo en lugar de abandonarlo");
        if (db.update("DELETE FROM group_members WHERE group_id=? AND user_id=?", groupId, memberId) != 1) throw missing();
    }
    public GroupDetails details(String email, Long groupId) {
        Long userId = user(email); member(groupId, userId);
        boolean owner = db.queryForObject("SELECT owner_id FROM review_groups WHERE id=?", Long.class, groupId).equals(userId);
        return new GroupDetails(db.query("""
            SELECT u.id,u.display_name,u.id=g.owner_id FROM group_members m JOIN app_users u ON u.id=m.user_id JOIN review_groups g ON g.id=m.group_id
            WHERE m.group_id=? ORDER BY u.id=g.owner_id DESC, LOWER(u.display_name)
            """, (row, index) -> new GroupMember(row.getLong(1), row.getString(2), row.getBoolean(3)), groupId),
            owner ? db.query("""
                SELECT u.id,u.email,u.display_name FROM group_invitations i JOIN app_users u ON u.id=i.user_id WHERE i.group_id=? ORDER BY LOWER(u.display_name)
                """, (row, index) -> new PendingInvite(row.getLong(1), row.getString(2), row.getString(3)), groupId) : List.of(),
            lists.groupLists(email, groupId));
    }
}
