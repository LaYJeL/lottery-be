package com.game.lottery.repository;

import com.game.lottery.model.PostbackEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface PostbackEventRepository extends JpaRepository<PostbackEvent, UUID> {
}
