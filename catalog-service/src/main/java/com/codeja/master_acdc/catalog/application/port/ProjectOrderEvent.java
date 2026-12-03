package com.codeja.master_acdc.catalog.application.port;

import com.codeja.master_acdc.catalog.domain.model.ProjectOrderEventCommand;

/** Proyecta un evento de Pedidos ya traducido a un comando del núcleo. */
public interface ProjectOrderEvent {

  void project(ProjectOrderEventCommand command);
}
