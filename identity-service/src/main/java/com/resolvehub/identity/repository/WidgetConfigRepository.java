package com.resolvehub.identity.repository;

import com.resolvehub.identity.entity.WidgetConfig;
import org.springframework.data.jpa.repository.*;
import java.util.*;

public interface WidgetConfigRepository extends JpaRepository<WidgetConfig, WidgetConfig.IdPair> {
    
}
